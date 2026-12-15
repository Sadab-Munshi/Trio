package main

// C entry points for the embedded Tailscale node (deps/rclone-mobile/tsnet).
// Functions returning char* return a malloc'd JSON string the caller frees
// with TrioTsFreeString: {"ok":true[,"result":...]} or {"ok":false,"error":"..."}.

/*
#include <stdlib.h>

typedef void (*trio_ts_log_fn)(const char *line);
static void trio_ts_call_log(trio_ts_log_fn fn, const char *line) { if (fn) fn(line); }
*/
import "C"

import (
	"encoding/json"
	"sync"
	"time"
	"unsafe"

	"github.com/Sadab-Munshi/Trio/deps/rclone-mobile/tsnet"
)

var (
	tsLogMu sync.Mutex
	tsLogFn C.trio_ts_log_fn
)

func tsResult(extra string, err error) *C.char {
	if err != nil {
		b, _ := json.Marshal(map[string]any{"ok": false, "error": err.Error()})
		return C.CString(string(b))
	}
	if extra != "" {
		return C.CString(`{"ok":true,"result":` + extra + `}`)
	}
	return C.CString(`{"ok":true}`)
}

// TrioTsSetLogger registers where the node's log lines go (the app forwards
// them to AppLogger). NULL turns logging off.
//
//export TrioTsSetLogger
func TrioTsSetLogger(fn C.trio_ts_log_fn) {
	tsLogMu.Lock()
	tsLogFn = fn
	tsLogMu.Unlock()
	if fn == nil {
		tsnet.SetLogger(nil)
		return
	}
	tsnet.SetLogger(func(line string) {
		tsLogMu.Lock()
		f := tsLogFn
		tsLogMu.Unlock()
		cs := C.CString(line)
		C.trio_ts_call_log(f, cs)
		C.free(unsafe.Pointer(cs))
	})
}

// TrioTsSetDefaultRouteInterface passes the OS default interface name (from
// NWPathMonitor, e.g. "en0" / "pdp_ip0") to the node's network monitor.
//
//export TrioTsSetDefaultRouteInterface
func TrioTsSetDefaultRouteInterface(ifName *C.char) {
	tsnet.SetDefaultRouteInterface(C.GoString(ifName))
}

// TrioTsSetControlURL sets the coordination server for the next
// TrioTsStart ("" = Tailscale's own; FEAT-261108-01). Only https URLs are
// accepted; the error says why a value was refused.
//
//export TrioTsSetControlURL
func TrioTsSetControlURL(controlURL *C.char) *C.char {
	return tsResult("", tsnet.SetControlURL(C.GoString(controlURL)))
}

// TrioTsStart starts the node. authKey may be empty (interactive login; the
// AuthURL then shows up in TrioTsStatus).
//
//export TrioTsStart
func TrioTsStart(authKey, hostname, stateDir *C.char) *C.char {
	return tsResult("", tsnet.Start(C.GoString(authKey), C.GoString(hostname), C.GoString(stateDir)))
}

// TrioTsSetAcceptRoutes accepts (1) or ignores (0) subnet routes that
// peers advertise. Tailscale defaults to accepting; the app sets its own
// setting (default off) after TrioTsStart.
//
//export TrioTsSetAcceptRoutes
func TrioTsSetAcceptRoutes(on C.int) *C.char {
	return tsResult("", tsnet.SetAcceptRoutes(on != 0))
}

// TrioTsStop stops the SOCKS listener and the node (the login is kept).
//
//export TrioTsStop
func TrioTsStop() *C.char {
	return tsResult("", tsnet.Stop())
}

// TrioTsLogout signs the node out and stops it.
//
//export TrioTsLogout
func TrioTsLogout() *C.char {
	return tsResult("", tsnet.Logout())
}

// TrioTsStatus returns the node status as JSON.
//
//export TrioTsStatus
func TrioTsStatus() *C.char {
	return tsResult(tsnet.StatusJSON(), nil)
}

// TrioTsRoutes returns the prefixes currently reachable through the tailnet
// and the MagicDNS suffix.
//
//export TrioTsRoutes
func TrioTsRoutes() *C.char {
	return tsResult(tsnet.RoutesJSON(), nil)
}

// TrioTsDialTest dials addr ("host:port") through the tailnet.
//
//export TrioTsDialTest
func TrioTsDialTest(addr *C.char, timeoutMs C.int) *C.char {
	d, err := tsnet.DialTest(C.GoString(addr), time.Duration(timeoutMs)*time.Millisecond)
	if err != nil {
		return tsResult("", err)
	}
	b, _ := json.Marshal(map[string]any{"ms": d.Milliseconds()})
	return tsResult(string(b), nil)
}

// TrioTsListenSocks starts a local SOCKS5 proxy on addr ("127.0.0.1:0" picks
// a port). The result carries the bound address and generated credentials.
//
//export TrioTsListenSocks
func TrioTsListenSocks(addr *C.char) *C.char {
	return tsResult(tsnet.ListenSocks(C.GoString(addr)))
}

// TrioTsFreeString frees a string returned by the functions above.
//
//export TrioTsFreeString
func TrioTsFreeString(s *C.char) {
	C.free(unsafe.Pointer(s))
}
