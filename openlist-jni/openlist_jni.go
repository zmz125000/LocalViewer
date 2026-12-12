package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"database/sql"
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

	"github.com/OpenListTeam/OpenList/v4/cmd/flags"
	_ "github.com/OpenListTeam/OpenList/v4/drivers"
	"github.com/OpenListTeam/OpenList/v4/drivers/base"
	"github.com/OpenListTeam/OpenList/v4/internal/bootstrap"
	"github.com/OpenListTeam/OpenList/v4/internal/bootstrap/data"
	"github.com/OpenListTeam/OpenList/v4/internal/conf"
	"github.com/OpenListTeam/OpenList/v4/internal/model"
	opennet "github.com/OpenListTeam/OpenList/v4/internal/net"
	"github.com/OpenListTeam/OpenList/v4/internal/op"
	"github.com/OpenListTeam/OpenList/v4/internal/sign"
	"github.com/OpenListTeam/OpenList/v4/pkg/utils"
	"github.com/OpenListTeam/OpenList/v4/server"
	"github.com/OpenListTeam/OpenList/v4/server/common"
	"github.com/OpenListTeam/OpenList/v4/server/handles"
	"github.com/OpenListTeam/OpenList/v4/server/middlewares"
	"github.com/gin-gonic/gin"
	_ "github.com/mattn/go-sqlite3"
	"github.com/sirupsen/logrus"
	"gorm.io/gorm"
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
		v = "4.x-embedded"
	}
	return C.CString(v)
}

func startServer(dataDir, host string, port int, adminPassword, storageKey string) (err error) {
	defer func() {
		if failure := recover(); failure != nil {
			err = fmt.Errorf("start OpenList: %v", failure)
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
		return errors.New("OpenList requires an authenticated loopback endpoint")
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
			_, _ = fmt.Fprintf(os.Stderr, "OpenList HTTP server error: %v\n", err)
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
		logger.ExitFunc = func(code int) { panic(fmt.Errorf("OpenList initialization failed (exit %d); see OpenList log", code)) }
	}
	defer func() {
		if failure := recover(); failure != nil {
			err = fmt.Errorf("initialize OpenList: %v", failure)
		}
	}()

	if err := initConfig(dataDir); err != nil {
		return err
	}
	if err := importAlistDatabase(dataDir); err != nil {
		return fmt.Errorf("import AList database: %w", err)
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
	data.InitData()
	bootstrap.InitStreamLimit()
	bootstrap.InitUpgradePatch()
	admin, err := op.GetAdmin()
	if errors.Is(err, gorm.ErrRecordNotFound) {
		admin = &model.User{
			Username:   "admin",
			Role:       model.ADMIN,
			BasePath:   "/",
			Authn:      "[]",
			Permission: 0x73FF, // OpenList admin defaults plus WebDAV write access.
		}
		if err := op.CreateUser(admin.SetPassword(adminPassword)); err != nil {
			return fmt.Errorf("create OpenList admin: %w", err)
		}
	} else if err != nil {
		return fmt.Errorf("load OpenList admin: %w", err)
	} else if err := admin.ValidateRawPassword(adminPassword); err != nil {
		if err := op.UpdateUser(admin.SetPassword(adminPassword)); err != nil {
			return fmt.Errorf("set OpenList admin password: %w", err)
		}
	}
	if err := saveConfigVersion(); err != nil {
		return fmt.Errorf("save OpenList configuration: %w", err)
	}
	bootstrap.InitTaskManager()
	return bootstrap.LoadStoragesForEmbedded()
}

func initConfig(dataDir string) error {
	if !filepath.IsAbs(dataDir) {
		return errors.New("OpenList data directory must be absolute")
	}
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return err
	}
	flags.DataDir = dataDir
	conf.DataDir = dataDir
	conf.Conf = conf.DefaultConfig(dataDir)
	configFile := filepath.Join(dataDir, "config.json")
	conf.ConfigPath = configFile
	if content, err := os.ReadFile(configFile); err == nil {
		if err := utils.Json.Unmarshal(content, conf.Conf); err != nil {
			return fmt.Errorf("read OpenList configuration: %w", err)
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	bootstrap.LastLaunchedVersion = conf.Conf.LastLaunchedVersion
	if bootstrap.LastLaunchedVersion == "" {
		// Run the OpenList driver migrations on the first start, including imports
		// from the app's embedded AList v3.66 database.
		bootstrap.LastLaunchedVersion = "v3.66.0"
	}
	if conf.Conf.Database.Type != "sqlite3" {
		return errors.New("embedded OpenList supports only SQLite")
	}
	conf.Conf.Database.DBFile = filepath.Join(dataDir, "data.db")
	conf.Conf.TempDir = filepath.Join(dataDir, "temp")
	conf.Conf.Log.Name = filepath.Join(dataDir, "log", "openlist.log")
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
		opennet.DefaultConcurrencyLimit = &opennet.ConcurrencyLimit{Limit: uint32(conf.Conf.MaxConcurrency)}
	}
	base.InitClient()
	return nil
}

func saveConfigVersion() error {
	if conf.Conf.LastLaunchedVersion == conf.Version {
		return nil
	}
	conf.Conf.LastLaunchedVersion = conf.Version
	content, err := utils.Json.MarshalIndent(conf.Conf, "", "  ")
	if err != nil {
		return err
	}
	staged := conf.ConfigPath + ".tmp"
	defer os.Remove(staged)
	if err := os.WriteFile(staged, content, 0o600); err != nil {
		return err
	}
	return os.Rename(staged, conf.ConfigPath)
}

// Preserve storage IDs and credentials without changing the database used by AList.
func importAlistDatabase(dataDir string) error {
	target := conf.Conf.Database.DBFile
	if _, err := os.Stat(target); err == nil {
		return nil
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	legacy := filepath.Join(filepath.Dir(dataDir), "alist", "data.db")
	if legacy == target {
		return nil
	}
	if _, err := os.Stat(legacy); errors.Is(err, os.ErrNotExist) {
		return nil
	} else if err != nil {
		return err
	}

	stagingDir, err := os.MkdirTemp(dataDir, ".alist-import-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(stagingDir)
	staged := filepath.Join(stagingDir, "data.db")

	sourceURL := url.URL{Scheme: "file", Path: legacy, RawQuery: "mode=ro"}
	source, err := sql.Open("sqlite3", sourceURL.String())
	if err != nil {
		return err
	}
	// SQLite includes committed changes from the WAL in the snapshot.
	_, err = source.Exec("VACUUM INTO ?", staged)
	_ = source.Close()
	if err != nil {
		return err
	}

	snapshot, err := sql.Open("sqlite3", staged)
	if err != nil {
		return err
	}
	// AList v3.66 stores its built-in role IDs in JSON arrays. OpenList expects
	// the same IDs as scalar integers for the embedded admin and guest accounts.
	_, err = snapshot.Exec(`
		UPDATE x_users SET role = CASE username WHEN 'admin' THEN ? ELSE ? END
		WHERE (username = 'admin' AND CAST(role AS TEXT) = '[2]')
		   OR (username = 'guest' AND CAST(role AS TEXT) = '[1]')
	`, model.ADMIN, model.GUEST)
	closeErr := snapshot.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(staged, target)
}

func embeddedRouter() *gin.Engine {
	gin.SetMode(gin.ReleaseMode)
	router := gin.New()
	_ = router.SetTrustedProxies(nil)
	router.Use(gin.Recovery())
	common.SecretKey = []byte(conf.Conf.JwtSecret)
	router.GET("/ping", func(c *gin.Context) {
		select {
		case <-conf.StoragesLoadSignal():
			c.String(http.StatusOK, "pong")
		default:
			c.Status(http.StatusServiceUnavailable)
		}
	})
	server.WebDav(router.Group("/dav", middlewares.StoragesLoaded))
	// Some drivers, including Alias and Netease Music, return signed URLs
	// pointing back to OpenList for the actual file contents.
	files := router.Group("", middlewares.StoragesLoaded, middlewares.PathParse, requireSignedFile)
	files.GET("/d/*path", handles.Down)
	files.HEAD("/d/*path", handles.Down)
	files.GET("/p/*path", handles.Proxy)
	files.HEAD("/p/*path", handles.Proxy)
	router.POST("/api/auth/login", handles.Login)
	admin := router.Group("/api/admin", middlewares.Auth(false), middlewares.AuthAdmin)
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
	path := c.Request.Context().Value(conf.PathKey).(string)
	if err := sign.Verify(path, strings.TrimSuffix(c.Query("sign"), "/")); err != nil {
		c.AbortWithStatus(http.StatusUnauthorized)
		return
	}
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
