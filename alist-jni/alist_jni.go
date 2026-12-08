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
	"os"
	"path/filepath"
	"sync"
	"time"
	"unsafe"

	"github.com/alist-org/alist/v3/cmd"
	"github.com/alist-org/alist/v3/cmd/flags"
	_ "github.com/alist-org/alist/v3/drivers"
	"github.com/alist-org/alist/v3/internal/bootstrap"
	"github.com/alist-org/alist/v3/internal/conf"
	"github.com/alist-org/alist/v3/internal/op"
	"github.com/alist-org/alist/v3/server"
	"github.com/gin-gonic/gin"
	"golang.org/x/net/http2"
	"golang.org/x/net/http2/h2c"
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
func alistStart(cDataDir *C.char, cHost *C.char, cPort C.int, cAdminPassword *C.char) *C.char {
	dataDir := C.GoString(cDataDir)
	host := C.GoString(cHost)
	port := int(cPort)
	adminPassword := C.GoString(cAdminPassword)

	if err := startServer(dataDir, host, port, adminPassword); err != nil {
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

func startServer(dataDir, host string, port int, adminPassword string) (retErr error) {
	mu.Lock()
	defer mu.Unlock()

	if running {
		return nil
	}
	if dataDir == "" {
		return errors.New("dataDir must not be empty")
	}
	if host == "" {
		host = "127.0.0.1"
	}

	defer func() {
		if r := recover(); r != nil {
			retErr = fmt.Errorf("alist panic: %v", r)
		}
	}()

	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return fmt.Errorf("mkdir dataDir: %w", err)
	}
	_ = os.Chdir(dataDir)

	if !initialized {
		flags.DataDir = dataDir
		flags.ForceBinDir = false
		flags.NoPrefix = false
		flags.Debug = false
		flags.Dev = false

		cmd.Init()
		conf.Conf.Scheme.Address = host
		conf.Conf.Scheme.HttpsPort = -1
		conf.Conf.Log.MaxSize = 5
		conf.Conf.Log.MaxBackups = 2
		conf.Conf.Log.Name = filepath.Join(dataDir, "log", "alist.log")
		bootstrap.InitTaskManager()
		bootstrap.LoadStorages()

		gin.SetMode(gin.ReleaseMode)
		r := gin.New()
		r.Use(gin.Recovery())
		server.Init(r)
		router = r
		initialized = true
	}

	if adminPassword != "" {
		if admin, err := op.GetAdmin(); err == nil && admin != nil {
			admin.SetPassword(adminPassword)
			if err := op.UpdateUser(admin); err != nil {
				return fmt.Errorf("update admin password: %w", err)
			}
		}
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

	var handler http.Handler = router
	if conf.Conf.Scheme.EnableH2c {
		handler = h2c.NewHandler(router, &http2.Server{})
	}
	srv := &http.Server{Handler: handler}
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
	mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	return srv.Shutdown(ctx)
}

// Keep unsafe referenced for cgo.
var _ = unsafe.Pointer(nil)

func main() {}
