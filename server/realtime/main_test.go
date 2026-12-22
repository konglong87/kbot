package main

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

const sdp = "v=0\r\nm=audio 9 RTP/AVP 0\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n"

func invoke(g *gateway, path, body, access string) *httptest.ResponseRecorder {
	req := httptest.NewRequest("POST", path, strings.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+access)
	req.Header.Set("X-KBot-Workspace", g.workspace)
	req.Header.Set("Content-Type", sdpType)
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req)
	return w
}
func TestForward(t *testing.T) {
	peer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer upstream" || r.Method != "POST" {
			t.Error("wrong auth or method")
		}
		switch r.URL.RequestURI() {
		case "/api/v1/tokens?expire_in_seconds=120":
			fmt.Fprintf(w, `{"token":"st-test","expires_at":%d,"extra":"hidden"}`, time.Now().Unix()+ttl)
		case "/api/v1/webrtc/realtime?model=" + model:
			if r.Header.Get("Content-Type") != sdpType {
				t.Error("wrong type")
			}
			fmt.Fprint(w, sdp)
		default:
			t.Error("wrong path")
		}
	}))
	defer peer.Close()
	g := &gateway{client: peer.Client(), origin: peer.URL, workspace: "test", key: "upstream", access: "test"}
	if w := invoke(g, tokenPath, "", g.access); w.Code != 200 || !strings.Contains(w.Body.String(), "st-test") || strings.Contains(w.Body.String(), "hidden") || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal(w.Code)
	}
	if w := invoke(g, sdpPath, sdp, g.access); w.Code != 200 || w.Body.String() != sdp {
		t.Fatal(w.Code)
	}
}
func TestGuards(t *testing.T) {
	g := &gateway{access: "test", workspace: "test"}
	for _, tc := range []struct {
		path, body, auth string
		status           int
	}{{tokenPath, "", "no", 401}, {tokenPath + "?x=1", "", "test", 400}, {sdpPath, "bad", "test", 400}, {sdpPath, strings.Repeat("x", maxBytes+1), "test", 413}, {"/other", "", "test", 404}} {
		if w := invoke(g, tc.path, tc.body, tc.auth); w.Code != tc.status {
			t.Fatal(w.Code)
		}
	}
	g.used = perMinute
	g.window = time.Now()
	if invoke(g, tokenPath, "", g.access).Code != 429 {
		t.Fatal("rate limit")
	}
}
func TestRejectUpstreamErrorOrWrongCredential(t *testing.T) {
	for _, code := range []int{200, 403, 500} {
		peer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(code)
			fmt.Fprint(w, `{"token":"sk-private","expires_at":1}`)
		}))
		g := &gateway{client: peer.Client(), origin: peer.URL, workspace: "test", access: "test"}
		w := invoke(g, tokenPath, "", g.access)
		peer.Close()
		if w.Code < 400 || w.Body.Len() != 0 {
			t.Fatal("unexpected upstream data")
		}
	}
}
