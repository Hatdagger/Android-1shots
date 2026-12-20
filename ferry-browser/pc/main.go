// Ferry Dock: the PC side of Ferry Browser.
//
// Run it on a PC on the same Wi-Fi as the phone. Ferry finds it, you type the
// pairing code it shows once, and then any download you send to "My PC" is
// saved here, one file at a time, so the queue can run unattended.
//
// Only Go's standard library is used, so one file builds for Windows, Mac and Linux.
package main

import (
	"crypto/rand"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	httpPort  = 8737
	udpPort   = 8738
	maxTries  = 3
	userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
)

//go:embed page.html
var page string

type Config struct {
	Key    string `json:"key"`
	Name   string `json:"name"`
	Folder string `json:"folder"`
}

type Item struct {
	ID       int64  `json:"id"`
	URL      string `json:"url"`
	Name     string `json:"name"`
	Folder   string `json:"folder"`
	KeepBoth bool   `json:"keepBoth"`
	Cookie   string `json:"cookie,omitempty"`
	UA       string `json:"ua,omitempty"`
	Referer  string `json:"referer,omitempty"`
	Status   string `json:"status"` // waiting, downloading, done, failed, skipped
	Tries    int    `json:"tries"`
	Error    string `json:"error,omitempty"`
	Saved    string `json:"saved,omitempty"` // full path once a name is picked
	Done     int64  `json:"done"`
	Total    int64  `json:"total"`
}

var (
	mu      sync.Mutex
	cfg     Config
	items   []*Item
	paused  bool
	wake    = make(chan struct{}, 1)
	dataDir string
	cancel  = map[int64]chan struct{}{}
)

func main() {
	dir, err := os.UserConfigDir()
	if err != nil {
		dir = "."
	}
	dataDir = filepath.Join(dir, "FerryDock")
	os.MkdirAll(dataDir, 0o755)
	loadConfig()
	loadQueue()

	go discovery()
	go worker()

	http.HandleFunc("/", handlePage)
	http.HandleFunc("/api/hello", handleHello)
	http.HandleFunc("/api/add", auth(handleAdd))
	http.HandleFunc("/api/list", auth(handleList))
	http.HandleFunc("/api/action", auth(handleAction))
	http.HandleFunc("/api/folder", localOnly(handleFolder))

	fmt.Println("==============================================")
	fmt.Println("  Ferry Dock is running on", cfg.Name)
	fmt.Println()
	fmt.Println("  Pairing code:  ", cfg.Key)
	fmt.Println("  Saving to:     ", cfg.Folder)
	fmt.Println()
	fmt.Println("  In Ferry on your phone: Settings > Send downloads to PC.")
	fmt.Println("  Leave this window open while downloads run.")
	fmt.Printf("  Queue in your browser: http://localhost:%d\n", httpPort)
	fmt.Println("==============================================")

	ln, err := net.Listen("tcp", fmt.Sprintf(":%d", httpPort))
	if err != nil {
		fmt.Println("Couldn't start: is Ferry Dock already running?", err)
		time.Sleep(10 * time.Second)
		os.Exit(1)
	}
	go openBrowser(fmt.Sprintf("http://localhost:%d", httpPort))
	log.Fatal(http.Serve(ln, nil))
}

// ---- settings and saved queue ----------------------------------------------------------

func loadConfig() {
	b, err := os.ReadFile(filepath.Join(dataDir, "config.json"))
	if err == nil {
		json.Unmarshal(b, &cfg)
	}
	if cfg.Key == "" {
		n, _ := rand.Int(rand.Reader, big.NewInt(900000))
		cfg.Key = strconv.FormatInt(n.Int64()+100000, 10)
	}
	if cfg.Name == "" {
		cfg.Name, _ = os.Hostname()
		if cfg.Name == "" {
			cfg.Name = "My PC"
		}
	}
	if cfg.Folder == "" {
		home, _ := os.UserHomeDir()
		cfg.Folder = filepath.Join(home, "Downloads")
	}
	saveConfig()
}

func saveConfig() {
	b, _ := json.MarshalIndent(cfg, "", "  ")
	os.WriteFile(filepath.Join(dataDir, "config.json"), b, 0o600)
}

func loadQueue() {
	b, err := os.ReadFile(filepath.Join(dataDir, "queue.json"))
	if err != nil {
		return
	}
	var q struct {
		Paused bool    `json:"paused"`
		Items  []*Item `json:"items"`
	}
	if json.Unmarshal(b, &q) == nil {
		items, paused = q.Items, q.Paused
		for _, it := range items {
			if it.Status == "downloading" {
				it.Status = "waiting" // was cut off when Ferry Dock closed: carry on from the partial file
			}
		}
	}
}

// saveQueue must be called with mu held.
func saveQueue() {
	b, _ := json.MarshalIndent(struct {
		Paused bool    `json:"paused"`
		Items  []*Item `json:"items"`
	}{paused, items}, "", "  ")
	tmp := filepath.Join(dataDir, "queue.json.tmp")
	if os.WriteFile(tmp, b, 0o600) == nil {
		os.Rename(tmp, filepath.Join(dataDir, "queue.json"))
	}
}

func poke() {
	select {
	case wake <- struct{}{}:
	default:
	}
}

// ---- finding the PC from the phone -----------------------------------------------------

// The phone broadcasts "FERRY?" on the local network; every Ferry Dock answers with its name.
func discovery() {
	conn, err := net.ListenUDP("udp4", &net.UDPAddr{Port: udpPort})
	if err != nil {
		fmt.Println("Phones can't find this PC automatically (", err, "). Type its address in Ferry instead.")
		return
	}
	buf := make([]byte, 64)
	for {
		n, from, err := conn.ReadFromUDP(buf)
		if err != nil {
			continue
		}
		if strings.TrimSpace(string(buf[:n])) == "FERRY?" {
			mu.Lock()
			name := cfg.Name
			mu.Unlock()
			conn.WriteToUDP([]byte(fmt.Sprintf("FERRY|%s|%d", name, httpPort)), from)
		}
	}
}

// ---- HTTP API ------------------------------------------------------------------------------

// isLocal: the request comes from the page Ferry Dock serves on this PC. Other web pages
// open in the PC's browser can also reach localhost, so they're shut out by checking the
// Host and Origin headers (a page on another site can't fake those).
func isLocal(r *http.Request) bool {
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return false
	}
	h := r.Host
	if hh, _, err := net.SplitHostPort(h); err == nil {
		h = hh
	}
	if h != "localhost" && h != "127.0.0.1" && h != "::1" {
		return false
	}
	if o := r.Header.Get("Origin"); o != "" {
		want1 := fmt.Sprintf("http://localhost:%d", httpPort)
		want2 := fmt.Sprintf("http://127.0.0.1:%d", httpPort)
		if o != want1 && o != want2 {
			return false
		}
	}
	return true
}

func auth(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		key := cfg.Key
		mu.Unlock()
		if !isLocal(r) && r.Header.Get("X-Ferry-Key") != key {
			http.Error(w, "wrong pairing code", http.StatusUnauthorized)
			return
		}
		h(w, r)
	}
}

func localOnly(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !isLocal(r) {
			http.Error(w, "only from this PC", http.StatusForbidden)
			return
		}
		h(w, r)
	}
}

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(v)
}

func handlePage(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	if !isLocal(r) {
		http.Error(w, "Open this page on the PC running Ferry Dock.", http.StatusForbidden)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	io.WriteString(w, page)
}

// Phone checks the pairing code with this: 200 with the PC's name when the key is right.
func handleHello(w http.ResponseWriter, r *http.Request) {
	mu.Lock()
	defer mu.Unlock()
	writeJSON(w, map[string]any{
		"app":    "FerryDock",
		"name":   cfg.Name,
		"paired": r.Header.Get("X-Ferry-Key") == cfg.Key || isLocal(r),
		"key":    keyIfLocal(r),
		"folder": cfg.Folder,
	})
}

func keyIfLocal(r *http.Request) string {
	if isLocal(r) {
		return cfg.Key
	}
	return ""
}

func handleAdd(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "POST", http.StatusMethodNotAllowed)
		return
	}
	var in []Item
	body, _ := io.ReadAll(io.LimitReader(r.Body, 4<<20))
	if err := json.Unmarshal(body, &in); err != nil {
		var one Item
		if err2 := json.Unmarshal(body, &one); err2 != nil {
			http.Error(w, "bad request", http.StatusBadRequest)
			return
		}
		in = []Item{one}
	}
	mu.Lock()
	ahead := 0
	for _, it := range items {
		if it.Status == "waiting" || it.Status == "downloading" {
			ahead++
		}
	}
	id := time.Now().UnixMilli()
	for i := range in {
		it := in[i]
		if !strings.HasPrefix(it.URL, "http://") && !strings.HasPrefix(it.URL, "https://") {
			continue
		}
		it.ID = id
		id++
		it.Name = cleanName(it.Name)
		it.Folder = cleanFolder(it.Folder)
		it.Status, it.Tries, it.Error, it.Saved, it.Done, it.Total = "waiting", 0, "", "", 0, 0
		items = append(items, &it)
	}
	saveQueue()
	mu.Unlock()
	poke()
	writeJSON(w, map[string]any{"ok": true, "ahead": ahead})
}

func handleList(w http.ResponseWriter, r *http.Request) {
	mu.Lock()
	defer mu.Unlock()
	type view struct {
		ID     int64  `json:"id"`
		Name   string `json:"name"`
		Folder string `json:"folder"`
		Status string `json:"status"`
		Error  string `json:"error,omitempty"`
		Done   int64  `json:"done"`
		Total  int64  `json:"total"`
		Path   string `json:"path,omitempty"`
		Tries  int    `json:"tries"`
	}
	out := []view{}
	for _, it := range items {
		name := it.Name
		if it.Saved != "" {
			name = filepath.Base(it.Saved)
		}
		out = append(out, view{it.ID, name, it.Folder, it.Status, it.Error, it.Done, it.Total, it.Saved, it.Tries})
	}
	writeJSON(w, map[string]any{"name": cfg.Name, "folder": cfg.Folder, "paused": paused, "items": out})
}

func handleAction(w http.ResponseWriter, r *http.Request) {
	var a struct {
		ID     int64  `json:"id"`
		Action string `json:"action"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&a) != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	mu.Lock()
	switch a.Action {
	case "pause":
		paused = true
	case "resume":
		paused = false
	case "clear":
		keep := items[:0]
		for _, it := range items {
			if it.Status == "waiting" || it.Status == "downloading" {
				keep = append(keep, it)
			}
		}
		items = keep
	default:
		i := indexOf(a.ID)
		if i < 0 {
			mu.Unlock()
			http.Error(w, "no such download", http.StatusNotFound)
			return
		}
		it := items[i]
		switch a.Action {
		case "remove":
			if c, ok := cancel[it.ID]; ok {
				close(c)
				delete(cancel, it.ID)
			}
			items = append(items[:i], items[i+1:]...)
			if it.Status != "done" && it.Saved != "" {
				os.Remove(it.Saved + ".part")
			}
		case "retry":
			if it.Status == "failed" || it.Status == "skipped" {
				if it.Status == "skipped" {
					it.KeepBoth = true
				}
				it.Status, it.Tries, it.Error = "waiting", 0, ""
			}
		case "up", "down", "front":
			to := i - 1
			if a.Action == "down" {
				to = i + 1
			} else if a.Action == "front" {
				to = 0
			}
			if to >= 0 && to < len(items) {
				items = append(items[:i], items[i+1:]...)
				items = append(items[:to], append([]*Item{it}, items[to:]...)...)
			}
		}
	}
	saveQueue()
	mu.Unlock()
	poke()
	writeJSON(w, map[string]any{"ok": true})
}

// Lets the page on this PC pick another folder to save into.
func handleFolder(w http.ResponseWriter, r *http.Request) {
	var a struct {
		Folder string `json:"folder"`
		Name   string `json:"name"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&a) != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	mu.Lock()
	defer mu.Unlock()
	if f := strings.TrimSpace(a.Folder); f != "" {
		if err := os.MkdirAll(f, 0o755); err != nil {
			http.Error(w, "can't use that folder: "+err.Error(), http.StatusBadRequest)
			return
		}
		cfg.Folder = f
	}
	if n := strings.TrimSpace(a.Name); n != "" {
		cfg.Name = n
	}
	saveConfig()
	writeJSON(w, map[string]any{"ok": true, "folder": cfg.Folder, "name": cfg.Name})
}

func indexOf(id int64) int {
	for i, it := range items {
		if it.ID == id {
			return i
		}
	}
	return -1
}

// ---- the queue: one file at a time -------------------------------------------------------

func worker() {
	for {
		mu.Lock()
		var next *Item
		if !paused {
			for _, it := range items {
				if it.Status == "waiting" {
					next = it
					break
				}
			}
		}
		if next == nil {
			mu.Unlock()
			select {
			case <-wake:
			case <-time.After(30 * time.Second):
			}
			continue
		}
		if next.Saved == "" {
			dir := filepath.Join(cfg.Folder, filepath.FromSlash(next.Folder))
			path := filepath.Join(dir, next.Name)
			if exists(path) {
				if !next.KeepBoth {
					next.Status, next.Error = "skipped", "A file with this name was already there"
					saveQueue()
					mu.Unlock()
					continue
				}
				path = uniquePath(path)
			}
			next.Saved = path
		}
		next.Status = "downloading"
		next.Tries++
		stop := make(chan struct{})
		cancel[next.ID] = stop
		saveQueue()
		it := *next // copy of the request details for the download
		mu.Unlock()

		err := download(next, &it, stop)

		mu.Lock()
		delete(cancel, it.ID)
		if indexOf(it.ID) >= 0 { // still in the list (not removed while downloading)
			switch {
			case err == nil:
				next.Status, next.Error = "done", ""
				fmt.Println("Saved", next.Saved)
			case errors.Is(err, errStopped):
			case next.Tries >= maxTries:
				next.Status, next.Error = "failed", err.Error()
				fmt.Println("Failed", next.Name+":", err)
			default:
				next.Status, next.Error = "waiting", err.Error()
			}
			saveQueue()
		}
		mu.Unlock()
		if err != nil && !errors.Is(err, errStopped) {
			time.Sleep(3 * time.Second)
		}
	}
}

var errStopped = errors.New("stopped")

type progressWriter struct {
	f    *os.File
	live *Item
	stop chan struct{}
}

func (p *progressWriter) Write(b []byte) (int, error) {
	select {
	case <-p.stop:
		return 0, errStopped
	default:
	}
	n, err := p.f.Write(b)
	mu.Lock()
	p.live.Done += int64(n)
	mu.Unlock()
	return n, err
}

// download saves it.URL to it.Saved, picking up from a .part file left by an earlier try.
func download(live *Item, it *Item, stop chan struct{}) error {
	os.MkdirAll(filepath.Dir(it.Saved), 0o755)
	part := it.Saved + ".part"
	var have int64
	if st, err := os.Stat(part); err == nil {
		have = st.Size()
	}
	req, err := http.NewRequest("GET", it.URL, nil)
	if err != nil {
		return err
	}
	ua := it.UA
	if ua == "" {
		ua = userAgent
	}
	req.Header.Set("User-Agent", ua)
	if it.Cookie != "" {
		req.Header.Set("Cookie", it.Cookie)
	}
	if it.Referer != "" {
		req.Header.Set("Referer", it.Referer)
	}
	if have > 0 {
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-", have))
	}
	client := &http.Client{Timeout: 0}
	resp, err := client.Do(req)
	if err != nil {
		return friendly(err)
	}
	defer resp.Body.Close()

	flags := os.O_CREATE | os.O_WRONLY
	switch {
	case resp.StatusCode == http.StatusPartialContent && have > 0:
		flags |= os.O_APPEND
	case resp.StatusCode == http.StatusRequestedRangeNotSatisfiable && have > 0:
		// the partial file is already the whole thing
		resp.Body.Close()
		return os.Rename(part, it.Saved)
	case resp.StatusCode >= 200 && resp.StatusCode < 300:
		flags |= os.O_TRUNC
		have = 0
	default:
		return fmt.Errorf("server answered %d", resp.StatusCode)
	}
	mu.Lock()
	live.Done = have
	live.Total = -1
	if resp.ContentLength > 0 {
		live.Total = have + resp.ContentLength
	}
	mu.Unlock()

	f, err := os.OpenFile(part, flags, 0o644)
	if err != nil {
		return fmt.Errorf("couldn't write the file: %v", err)
	}
	_, err = io.Copy(&progressWriter{f: f, live: live, stop: stop}, resp.Body)
	f.Close()
	if err != nil {
		if errors.Is(err, errStopped) {
			return err
		}
		return friendly(err)
	}
	if resp.ContentLength > 0 {
		if st, e := os.Stat(part); e == nil && st.Size() < have+resp.ContentLength {
			return errors.New("connection dropped")
		}
	}
	return os.Rename(part, it.Saved)
}

func friendly(err error) error {
	s := err.Error()
	switch {
	case strings.Contains(s, "no such host"):
		return errors.New("no internet, or the site's address doesn't exist")
	case strings.Contains(s, "timeout"):
		return errors.New("the site stopped answering")
	case strings.Contains(s, "connection reset"), strings.Contains(s, "EOF"):
		return errors.New("connection dropped")
	}
	return err
}

// ---- file names ------------------------------------------------------------------------

func exists(p string) bool {
	_, err := os.Stat(p)
	return err == nil
}

func uniquePath(p string) string {
	ext := filepath.Ext(p)
	base := strings.TrimSuffix(p, ext)
	for n := 1; n < 10000; n++ {
		c := fmt.Sprintf("%s (%d)%s", base, n, ext)
		if !exists(c) && !exists(c+".part") {
			return c
		}
	}
	return fmt.Sprintf("%s (%d)%s", base, time.Now().Unix(), ext)
}

var badChars = regexp.MustCompile(`[\\/:*?"<>|\x00-\x1f]`)
var reserved = regexp.MustCompile(`(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\..*)?$`)

func cleanName(n string) string {
	n = strings.TrimSpace(badChars.ReplaceAllString(n, "_"))
	n = strings.TrimRight(strings.TrimLeft(n, "."), ". ")
	if n == "" {
		n = "download"
	}
	if reserved.MatchString(n) {
		n = "_" + n
	}
	if len(n) > 150 {
		ext := filepath.Ext(n)
		if len(ext) > 20 {
			ext = ""
		}
		n = n[:150-len(ext)] + ext
	}
	return n
}

func cleanFolder(f string) string {
	var parts []string
	for _, p := range strings.FieldsFunc(f, func(r rune) bool { return r == '/' || r == '\\' }) {
		p = strings.TrimSpace(p)
		if p == "" || p == "." || p == ".." {
			continue
		}
		parts = append(parts, cleanName(p))
	}
	return strings.Join(parts, "/")
}

func openBrowser(u string) {
	time.Sleep(500 * time.Millisecond)
	switch runtime.GOOS {
	case "windows":
		exec.Command("rundll32", "url.dll,FileProtocolHandler", u).Start()
	case "darwin":
		exec.Command("open", u).Start()
	default:
		exec.Command("xdg-open", u).Start()
	}
}
