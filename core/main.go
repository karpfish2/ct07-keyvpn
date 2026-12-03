// libxray.so: ядро Xray внутри процесса VpnService (io.github.keyvpn:vpn).
// TUN-вход Xray на Android берёт дескриптор из переменной окружения XRAY_TUN_FD, а дескриптор
// живёт только в этом процессе — поэтому библиотека, а не отдельный бинарник.
package main

/*
#include <jni.h>
#include <stdlib.h>

static const char* jstr_get(JNIEnv* env, jstring s) {
	return s ? (*env)->GetStringUTFChars(env, s, 0) : NULL;
}
static void jstr_release(JNIEnv* env, jstring s, const char* c) {
	if (s && c) (*env)->ReleaseStringUTFChars(env, s, c);
}
static jstring jstr_new(JNIEnv* env, const char* c) {
	return (*env)->NewStringUTF(env, c);
}
static jlongArray jlongs2(JNIEnv* env, jlong a, jlong b) {
	jlongArray r = (*env)->NewLongArray(env, 2);
	if (!r) return NULL;
	jlong v[2] = {a, b};
	(*env)->SetLongArrayRegion(env, r, 0, 2, v);
	return r;
}
*/
import "C"

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"time"
	"unsafe"

	"github.com/xtls/xray-core/infra/conf/serial"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/stats"
	xnet "github.com/xtls/xray-core/common/net"
)

var (
	mu   sync.Mutex
	inst *core.Instance
	up   stats.Counter
	down stats.Counter
)

func main() {}

func goString(env *C.JNIEnv, s C.jstring) string {
	c := C.jstr_get(env, s)
	if c == nil {
		return ""
	}
	defer C.jstr_release(env, s, c)
	return C.GoString(c)
}

func javaString(env *C.JNIEnv, s string) C.jstring {
	// NewStringUTF ждёт modified UTF-8: битые байты и NUL заменяем
	s = strings.ReplaceAll(strings.ToValidUTF8(s, "?"), "\x00", " ")
	c := C.CString(s)
	defer C.free(unsafe.Pointer(c))
	return C.jstr_new(env, c)
}

// start запускает ядро с JSON-конфигом; fd — дескриптор TUN от VpnService, dir — filesDir приложения
// (там roots.pem и журнал). Возвращает текст ошибки или null.
//
//export Java_io_github_keyvpn_Core_start
func Java_io_github_keyvpn_Core_start(env *C.JNIEnv, cls C.jclass, jcfg C.jstring, fd C.jint, jdir C.jstring) C.jstring {
	cfg, dir := goString(env, jcfg), goString(env, jdir)
	if err := start(cfg, int(fd), dir); err != nil {
		return javaString(env, err.Error())
	}
	var none C.jstring // null для Java
	return none
}

func start(cfg string, fd int, dir string) (err error) {
	defer func() {
		if r := recover(); r != nil {
			err = fmt.Errorf("panic: %v", r)
		}
	}()
	mu.Lock()
	defer mu.Unlock()
	if inst != nil {
		inst.Close()
		inst = nil
	}
	// 512 МБ ОЗУ: собирать мусор чаще и держаться под мягким пределом
	debug.SetGCPercent(50)
	debug.SetMemoryLimit(40 << 20)

	os.Setenv("XRAY_TUN_FD", strconv.Itoa(fd))
	os.Setenv("XRAY_LOCATION_ASSET", dir)
	// в хранилище прошивки (2016 г.) нет ISRG Root X1 и других новых корней
	if pem := filepath.Join(dir, "roots.pem"); fileExists(pem) {
		os.Setenv("SSL_CERT_FILE", pem)
	}

	pb, err := serial.LoadJSONConfig(strings.NewReader(cfg))
	if err != nil {
		return err
	}
	i, err := core.New(pb)
	if err != nil {
		return err
	}
	if err := i.Start(); err != nil {
		i.Close()
		return err
	}
	inst = i
	up, down = nil, nil
	if m, ok := i.GetFeature(stats.ManagerType()).(stats.Manager); ok {
		up = m.GetCounter("outbound>>>proxy>>>traffic>>>uplink")
		down = m.GetCounter("outbound>>>proxy>>>traffic>>>downlink")
	}
	return nil
}


func fileExists(p string) bool {
	_, err := os.Stat(p)
	return err == nil
}

//export Java_io_github_keyvpn_Core_stop
func Java_io_github_keyvpn_Core_stop(env *C.JNIEnv, cls C.jclass) {
	mu.Lock()
	defer mu.Unlock()
	if inst != nil {
		inst.Close()
		inst = nil
	}
	up, down = nil, nil
	runtime.GC()
	debug.FreeOSMemory()
}

// traffic: байты [отправлено, получено] через выход proxy с момента запуска.
//
//export Java_io_github_keyvpn_Core_traffic
func Java_io_github_keyvpn_Core_traffic(env *C.JNIEnv, cls C.jclass) C.jlongArray {
	mu.Lock()
	var a, b int64
	if up != nil {
		a = up.Value()
	}
	if down != nil {
		b = down.Value()
	}
	mu.Unlock()
	return C.jlongs2(env, C.jlong(a), C.jlong(b))
}

//export Java_io_github_keyvpn_Core_version
func Java_io_github_keyvpn_Core_version(env *C.JNIEnv, cls C.jclass) C.jstring {
	return javaString(env, core.Version()+" "+runtime.Version())
}

// delay: время HTTP-запроса к url через работающее ядро (как ходит трафик приложений), мс; <0 — ошибка.
// Вызывать не из главного потока.
//
//export Java_io_github_keyvpn_Core_delay
func Java_io_github_keyvpn_Core_delay(env *C.JNIEnv, cls C.jclass, jurl C.jstring) C.jlong {
	url := goString(env, jurl)
	mu.Lock()
	i := inst
	mu.Unlock()
	if i == nil {
		return -1
	}
	return C.jlong(delay(i, url))
}

func delay(i *core.Instance, url string) int64 {
	tr := &http.Transport{
		DisableKeepAlives: true,
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			dest, err := xnet.ParseDestination(network + ":" + addr)
			if err != nil {
				return nil, err
			}
			return core.Dial(ctx, i, dest)
		},
	}
	c := &http.Client{Transport: tr, Timeout: 12 * time.Second}
	t := time.Now()
	resp, err := c.Get(url)
	if err != nil {
		return -1
	}
	io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
	resp.Body.Close()
	return time.Since(t).Milliseconds()
}
