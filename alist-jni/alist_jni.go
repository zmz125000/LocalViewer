package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/alist-org/alist/v3/cmd/flags"
	_ "github.com/alist-org/alist/v3/drivers"
	"github.com/alist-org/alist/v3/drivers/base"
	"github.com/alist-org/alist/v3/internal/bootstrap"
	"github.com/alist-org/alist/v3/internal/bootstrap/data"
	"github.com/alist-org/alist/v3/internal/bootstrap/patch/v3_46_0"
	"github.com/alist-org/alist/v3/internal/conf"
	alistnet "github.com/alist-org/alist/v3/internal/net"
	"github.com/alist-org/alist/v3/internal/op"
	"github.com/alist-org/alist/v3/internal/sign"
	"github.com/alist-org/alist/v3/pkg/utils"
	"github.com/alist-org/alist/v3/server"
	"github.com/alist-org/alist/v3/server/common"
	"github.com/alist-org/alist/v3/server/handles"
	"github.com/alist-org/alist/v3/server/middlewares"
	"github.com/gin-gonic/gin"
	"github.com/sirupsen/logrus"
)

var (
	mu          sync.Mutex
	initialized bool
	running     bool
	actualPort  int
	httpSrv     *http.Server
	router      *gin.Engine
)

//export alistStart
func alistStart(cDataDir *C.char, cHost *C.char, cPort C.int, cAdminPassword, cStorageKey *C.char) *C.char {
	dataDir := C.GoString(cDataDir)
	host := C.GoString(cHost)
	port := int(cPort)
	adminPassword := C.GoString(cAdminPassword)

	if err := startServer(dataDir, host, port, adminPassword, C.GoString(cStorageKey)); err != nil {
		return C.CString(err.Error())
	}
	return C.CString("")
}

//export alistStop
func alistStop() *C.char {
	if err := stopServer(); err != nil {
		return C.CString(err.Error())
	}
	return C.CString("")
}

//export alistIsRunning
func alistIsRunning() C.int {
	mu.Lock()
	defer mu.Unlock()
	if running {
		return 1
	}
	return 0
}

//export alistGetPort
func alistGetPort() C.int {
	mu.Lock()
	defer mu.Unlock()
	return C.int(actualPort)
}

//export alistGetVersion
func alistGetVersion() *C.char {
	v := conf.Version
	if v == "" {
		v = "3.x-embedded"
	}
	return C.CString(v)
}

func startServer(dataDir, host string, port int, adminPassword, storageKey string) (err error) {
	defer func() {
		if failure := recover(); failure != nil {
			err = fmt.Errorf("start AList: %v", failure)
		}
	}()
	mu.Lock()
	defer mu.Unlock()

	if running {
		return nil
	}
	if dataDir == "" {
		return errors.New("dataDir must not be empty")
	}
	if host != "127.0.0.1" || adminPassword == "" {
		return errors.New("AList requires an authenticated loopback endpoint")
	}

	if !initialized {
		if err := initialize(dataDir, adminPassword, storageKey); err != nil {
			return err
		}
		router = embeddedRouter()
		initialized = true
	}

	ln, err := net.Listen("tcp", fmt.Sprintf("%s:%d", host, port))
	if err != nil && port > 0 {
		// Preferred port busy: fall back to an ephemeral loopback port.
		ln, err = net.Listen("tcp", fmt.Sprintf("%s:0", host))
	}
	if err != nil {
		return fmt.Errorf("listen %s:%d: %w", host, port, err)
	}

	boundPort := ln.Addr().(*net.TCPAddr).Port
	conf.Conf.Scheme.HttpPort = boundPort

	srv := &http.Server{
		Handler:           router,
		ReadHeaderTimeout: 5 * time.Second,
		IdleTimeout:       60 * time.Second,
	}
	httpSrv = srv
	actualPort = boundPort
	running = true

	go func() {
		err := srv.Serve(ln)
		mu.Lock()
		if httpSrv == srv {
			running = false
			actualPort = 0
			httpSrv = nil
		}
		mu.Unlock()
		if err != nil && !errors.Is(err, http.ErrServerClosed) {
			_, _ = fmt.Fprintf(os.Stderr, "alist http server error: %v\n", err)
		}
	}()

	return nil
}

// Convert the upstream CLI's fatal startup failures into a JNI error. Both
// loggers are restored before we start any server or storage goroutines.
func initialize(dataDir, adminPassword, storageKey string) (err error) {
	loggers := []*logrus.Logger{logrus.StandardLogger(), utils.Log}
	for _, logger := range loggers {
		exit := logger.ExitFunc
		defer func() { logger.ExitFunc = exit }()
		logger.ExitFunc = func(code int) { panic(fmt.Errorf("AList initialization failed (exit %d); see AList log", code)) }
	}
	defer func() {
		if failure := recover(); failure != nil {
			err = fmt.Errorf("initialize AList: %v", failure)
		}
	}()

	if err := initConfig(dataDir); err != nil {
		return err
	}
	bootstrap.Log()
	settingsCipher, err := registerStorageCipher(storageKey)
	if err != nil {
		return err
	}
	bootstrap.InitDB()
	if err := settingsCipher.migrate(); err != nil {
		return err
	}
	if v3_46_0.IsLegacyRoleDetected() {
		if err := v3_46_0.ConvertLegacyRoles(); err != nil {
			return err
		}
	}
	data.InitData()
	bootstrap.InitStreamLimit()
	if err := bootstrap.InitUpgradePatch(); err != nil {
		return err
	}
	admin, err := op.GetAdmin()
	if err != nil {
		return fmt.Errorf("load AList admin: %w", err)
	}
	admin.SetPassword(adminPassword)
	if err := op.UpdateUser(admin); err != nil {
		return fmt.Errorf("set AList admin password: %w", err)
	}
	bootstrap.InitTaskManager()
	return bootstrap.LoadStoragesForEmbedded()
}

func initConfig(dataDir string) error {
	if !filepath.IsAbs(dataDir) {
		return errors.New("AList data directory must be absolute")
	}
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return err
	}
	flags.DataDir = dataDir
	conf.Conf = conf.DefaultConfig()
	configFile := filepath.Join(dataDir, "config.json")
	if content, err := os.ReadFile(configFile); err == nil {
		if err := utils.Json.Unmarshal(content, conf.Conf); err != nil {
			return fmt.Errorf("read AList configuration: %w", err)
		}
	} else if errors.Is(err, os.ErrNotExist) {
		conf.Conf.LastLaunchedVersion = conf.Version
		content, err := utils.Json.MarshalIndent(conf.Conf, "", "  ")
		if err != nil {
			return err
		}
		if err := os.WriteFile(configFile, content, 0o600); err != nil {
			return err
		}
	} else {
		return err
	}
	bootstrap.LastLaunchedVersion = conf.Conf.LastLaunchedVersion
	if conf.Conf.Database.Type != "sqlite3" {
		return errors.New("embedded AList supports only SQLite")
	}
	conf.Conf.Database.DBFile = filepath.Join(dataDir, "data.db")
	conf.Conf.TempDir = filepath.Join(dataDir, "temp")
	conf.Conf.Log.Name = filepath.Join(dataDir, "log", "alist.log")
	conf.Conf.Log.MaxSize = 5
	conf.Conf.Log.MaxBackups = 2
	conf.Conf.Scheme.Address = "127.0.0.1"
	conf.Conf.Scheme.HttpsPort = -1
	conf.Conf.SiteURL = "/"
	conf.URL = &url.URL{Path: "/"}
	if err := os.MkdirAll(conf.Conf.TempDir, 0o700); err != nil {
		return err
	}
	if conf.Conf.MaxConcurrency > 0 {
		alistnet.DefaultConcurrencyLimit = &alistnet.ConcurrencyLimit{Limit: conf.Conf.MaxConcurrency}
	}
	base.InitClient()
	return nil
}

func embeddedRouter() *gin.Engine {
	gin.SetMode(gin.ReleaseMode)
	router := gin.New()
	router.Use(gin.Recovery(), middlewares.SessionRefresh)
	common.SecretKey = []byte(conf.Conf.JwtSecret)
	router.GET("/ping", func(c *gin.Context) {
		if !conf.StoragesLoaded.Load() {
			c.Status(http.StatusServiceUnavailable)
			return
		}
		c.String(http.StatusOK, "pong")
	})
	server.WebDav(router.Group("/dav", middlewares.StoragesLoaded))
	// Some drivers, including Alias and Netease Music, return signed URLs
	// pointing back to AList for the actual file contents.
	files := router.Group("", middlewares.StoragesLoaded, requireSignedFile)
	files.GET("/d/*path", handles.Down)
	files.HEAD("/d/*path", handles.Down)
	files.GET("/p/*path", handles.Proxy)
	files.HEAD("/p/*path", handles.Proxy)
	router.POST("/api/auth/login", handles.Login)
	admin := router.Group("/api/admin", middlewares.Auth, middlewares.AuthAdmin)
	admin.GET("/driver/list", handles.ListDriverInfo)
	admin.GET("/storage/list", handles.ListStorages)
	admin.POST("/storage/create", middlewares.StoragesLoaded, handles.CreateStorage)
	admin.POST("/storage/update", middlewares.StoragesLoaded, handles.UpdateStorage)
	admin.POST("/storage/delete", middlewares.StoragesLoaded, handles.DeleteStorage)
	admin.POST("/storage/enable", middlewares.StoragesLoaded, handles.EnableStorage)
	admin.POST("/storage/disable", middlewares.StoragesLoaded, handles.DisableStorage)
	admin.POST("/storage/load_all", middlewares.StoragesLoaded, handles.LoadAllStorages)
	return router
}

func requireSignedFile(c *gin.Context) {
	path := utils.FixAndCleanPath(c.Param("path"))
	if err := sign.Verify(path, strings.TrimSuffix(c.Query("sign"), "/")); err != nil {
		c.AbortWithStatus(http.StatusUnauthorized)
		return
	}
	c.Set("path", path)
	c.Next()
}

func stopServer() error {
	mu.Lock()
	srv := httpSrv
	if !running || srv == nil {
		running = false
		actualPort = 0
		httpSrv = nil
		mu.Unlock()
		return nil
	}
	running = false
	actualPort = 0
	httpSrv = nil
	defer mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if err := srv.Shutdown(ctx); err != nil {
		return srv.Close()
	}
	return nil
}

func main() {}
