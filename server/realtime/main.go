// Single-owner gateway. Only the HTTPS reverse proxy should reach this loopback listener.
package main

import (
	"bytes"
	"crypto/subtle"
	"encoding/json"
	"io"
	"log"
	"mime"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"sync"
	"time"
)

const (
	tokenPath = "/api/realtime/token"
	sdpPath   = "/api/realtime/sdp"
	sdpType   = "application/sdp"
	model     = "qwen3.8-omni-flash-realtime"
	maxBytes  = 128 << 10
	perMinute = 12
	ttl       = 120
)

var workspacePattern = regexp.MustCompile(`^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$`)
var accessPattern = regexp.MustCompile(`^kb-[a-zA-Z0-9_-]{32,128}$`)

type gateway struct {
	client                         *http.Client
	origin, workspace, key, access string
	mu                             sync.Mutex
	window                         time.Time
	used                           int
}

func (g *gateway) allow() bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if time.Since(g.window) >= time.Minute {
		g.window = time.Now()
		g.used = 0
	}
	if g.used >= perMinute {
		return false
	}
	g.used++
	return true
}
func (g *gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if r.Method != http.MethodPost || r.URL.RawQuery != "" || r.Header.Get("Origin") != "" {
		w.WriteHeader(400)
		return
	}
	if subtle.ConstantTimeCompare([]byte(r.Header.Get("Authorization")), []byte("Bearer "+g.access)) != 1 {
		w.WriteHeader(401)
		return
	}
	if r.Header.Get("X-KBot-Workspace") != g.workspace {
		w.WriteHeader(403)
		return
	}
	var path string
	switch r.URL.Path {
	case tokenPath:
		path = "/api/v1/tokens?expire_in_seconds=" + strconv.Itoa(ttl)
	case sdpPath:
		path = "/api/v1/webrtc/realtime?model=" + model
	default:
		w.WriteHeader(404)
		return
	}
	if !g.allow() {
		w.WriteHeader(429)
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxBytes))
	if err != nil {
		w.WriteHeader(413)
		return
	}
	if r.URL.Path == sdpPath {
		kind, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type"))
		if kind != sdpType || !validSDP(body) {
			w.WriteHeader(400)
			return
		}
	} else if len(body) != 0 {
		w.WriteHeader(400)
		return
	}
	req, err := http.NewRequestWithContext(r.Context(), http.MethodPost, g.origin+path, bytes.NewReader(body))
	if err != nil {
		w.WriteHeader(500)
		return
	}
	req.Header.Set("Authorization", "Bearer "+g.key)
	if r.URL.Path == sdpPath {
		req.Header.Set("Content-Type", sdpType)
	}
	resp, err := g.client.Do(req)
	if err != nil {
		w.WriteHeader(502)
		return
	}
	defer resp.Body.Close()
	log.Printf("operation=%s upstream_status=%d", r.URL.Path, resp.StatusCode)
	if resp.StatusCode != http.StatusOK {
		switch resp.StatusCode {
		case 400, 401, 403, 429:
			w.WriteHeader(resp.StatusCode)
		default:
			w.WriteHeader(502)
		}
		return
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, maxBytes+1))
	if err != nil || len(data) > maxBytes {
		w.WriteHeader(502)
		return
	}
	if r.URL.Path == sdpPath {
		if !validSDP(data) {
			w.WriteHeader(502)
			return
		}
		w.Header().Set("Content-Type", sdpType)
		w.Write(data)
		return
	}
	var grant struct {
		Token   string `json:"token"`
		Expires int64  `json:"expires_at"`
	}
	now := time.Now().Unix()
	if json.Unmarshal(data, &grant) != nil || !tokenPattern.MatchString(grant.Token) || grant.Expires <= now || grant.Expires > now+ttl+clockSkew {
		w.WriteHeader(502)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(grant)
}

const clockSkew = 15

var tokenPattern = regexp.MustCompile(`^st-[!-~]{1,1000}$`)

func validSDP(b []byte) bool {
	return bytes.HasPrefix(b, []byte("v=0")) && bytes.Contains(b, []byte("\nm=audio ")) && bytes.Contains(b, []byte("\nm=application "))
}
func main() {
	g := &gateway{workspace: os.Getenv("KBOT_WORKSPACE"), key: os.Getenv("DASHSCOPE_API_KEY"), access: os.Getenv("KBOT_GATEWAY_ACCESS"), client: &http.Client{Timeout: 12 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
	if !workspacePattern.MatchString(g.workspace) || g.key == "" || !accessPattern.MatchString(g.access) {
		log.Fatal("invalid workspace, API key or gateway access configuration")
	}
	g.origin = "https://" + g.workspace + ".cn-beijing.maas.aliyuncs.com"
	srv := &http.Server{Addr: "127.0.0.1:8787", Handler: g, ReadHeaderTimeout: 3 * time.Second, ReadTimeout: 5 * time.Second, WriteTimeout: 20 * time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8 << 10}
	log.Print("gateway=listening addr=127.0.0.1:8787")
	log.Fatal(srv.ListenAndServe())
}
