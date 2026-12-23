package main

import (
	"context"
	"crypto/tls"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"
)

type quietWriter struct{}

func (quietWriter) Write(data []byte) (int, error) { return len(data), nil }
func controlAddress() net.IP {
	host := os.Getenv("MMR_MEDIA_CONTROL_BIND")
	if host == "" {
		host = "127.0.0.1"
	}
	return net.ParseIP(host).To4()
}

func main() {
	secret := os.Getenv("MMR_MEDIA_CONTROL_SECRET")
	port, _ := strconv.Atoi(os.Getenv("MMR_MEDIA_CONTROL_PORT"))
	if port == 0 {
		port = 8766
	}
	if len(secret) < 43 || len(secret) > 128 || port < 1 || port > 65535 {
		fmt.Fprintln(os.Stderr, "MMR_VIDEO_CONFIG_INVALID")
		os.Exit(2)
	}
	engine, err := newEngine(secret)
	if err != nil {
		fmt.Fprintln(os.Stderr, "MMR_VIDEO_INIT_FAILED")
		os.Exit(2)
	}
	host := controlAddress()
	if host == nil || !(host.IsLoopback() || host.IsPrivate()) {
		log.Fatal("MMR_VIDEO_PRIVATE_BIND_REQUIRED")
	}
	var listener net.Listener
	address := net.JoinHostPort(host.String(), strconv.Itoa(port))
	// A local launcher can also provide a pinned TLS certificate. Never fall back on a partial pair.
	if host.IsLoopback() && os.Getenv("MMR_MEDIA_TLS_CERT") == "" && os.Getenv("MMR_MEDIA_TLS_KEY") == "" {
		listener, err = net.Listen("tcp4", address)
	} else {
		cert, loadErr := tls.LoadX509KeyPair(os.Getenv("MMR_MEDIA_TLS_CERT"), os.Getenv("MMR_MEDIA_TLS_KEY"))
		if loadErr != nil {
			log.Fatal("MMR_VIDEO_TLS_REQUIRED")
		}
		listener, err = tls.Listen("tcp4", address, &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12})
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "MMR_VIDEO_BIND_FAILED")
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if host.IsLoopback() {
		engine.shutdown = stop
	}
	server := &http.Server{Handler: engine, ReadHeaderTimeout: 3 * time.Second, ReadTimeout: 5 * time.Second, WriteTimeout: 15 * time.Second, IdleTimeout: 10 * time.Second, MaxHeaderBytes: 4096, ErrorLog: log.New(quietWriter{}, "", 0)}
	go func() {
		ticker := time.NewTicker(time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ticker.C:
				engine.expire()
			case <-ctx.Done():
				engine.close()
				_ = server.Close()
				return
			}
		}
	}()
	fmt.Println("MMR_VIDEO_SERVICE_READY")
	if err := server.Serve(listener); err != nil && err != http.ErrServerClosed {
		fmt.Fprintln(os.Stderr, "MMR_VIDEO_SERVE_FAILED")
	}
	engine.close()
}
