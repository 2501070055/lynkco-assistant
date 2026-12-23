'use strict';

/*
 * Kiwi VM UniverseSecNo2 kill guard (v2).
 *
 * Reverse-engineered kill path (runtime dump of the decrypted VM region):
 *   - The UniverseSecNo2 check logs "[hit] NoX", then calls getpid() and a
 *     raw-svc wrapper at libKwProtectSDK.so + 0x7301d0:
 *         mov x8, #0x81   ; SYS_kill
 *         svc #0          ; kill(getpid(), 24) then kill(getpid(), 9)
 *     and afterwards calls libc _exit/exit(0) from the same module range.
 *
 * This version ONLY interferes with calls coming from the Kiwi module
 * (caller LR inside libKwProtectSDK's mapping). libc exit/_exit/abort are
 * attached (not replaced), so other libraries (Weex/JSC etc.) calling
 * exit/abort normally are not affected — a previous global Interceptor.replace
 * broke Weex JS engine init (community page / SIGSEGV).
 */

var LOG_PATH = '/storage/emulated/0/Android/data/com.lynkco.customer/files/kiwi_guard.log';

var __installed = false;
var killWrapperHooked = false;
var pthreadExit = null;

function log(msg) {
  try { console.log('[kiwi-guard] ' + msg); } catch (e) { }
  try {
    var f = new File(LOG_PATH, 'a');
    f.write(msg + '\n');
    f.flush();
    f.close();
  } catch (e) { }
}

function modExport(modName, sym) {
  try {
    var m = Process.findModuleByName(modName);
    if (!m) {
      return null;
    }
    if (typeof m.findExportByName === 'function') {
      var p = m.findExportByName(sym);
      if (p) {
        return p;
      }
    }
    if (typeof m.getExportByName === 'function') {
      return m.getExportByName(sym);
    }
  } catch (e) { }
  return null;
}

function safeStr(p) {
  try {
    return p.isNull() ? null : p.readCString();
  } catch (e) {
    return null;
  }
}

function inKiwiModule(lr) {
  try {
    var m = Process.findModuleByName('libKwProtectSDK.so');
    if (!m) {
      return false;
    }
    return lr.compare(m.base) >= 0 && lr.compare(m.base.add(m.size)) < 0;
  } catch (e) {
    return false;
  }
}

function isSelfTarget(pid) {
  return pid === Process.id || pid === 0 || pid === -1 || pid === -Process.id;
}

function hookKillWrapper() {
  if (killWrapperHooked) {
    return true;
  }
  var m;
  try {
    m = Process.findModuleByName('libKwProtectSDK.so');
  } catch (e) { }
  if (!m) {
    return false;
  }
  try {
    var addr = m.base.add(0x7301d0);
    Interceptor.attach(addr, {
      onEnter: function () {
        try {
          var pid = this.context.x0.toInt32();
          var sig = this.context.x1.toInt32();
          log('KILLWRAPPER entry pid=' + pid + ' sig=' + sig);
          if (sig !== 0) {
            log('BLOCK kill via wrapper: sig ' + sig + ' -> 0');
            this.context.x1 = ptr(0);
          }
        } catch (e) {
          log('KILLWRAPPER hook error: ' + e);
        }
      }
    });
    killWrapperHooked = true;
    log('hooked Kiwi kill wrapper @' + addr + ' (libKwProtectSDK.so+0x7301d0)');
    return true;
  } catch (e) {
    log('hook kill wrapper failed: ' + e);
    return false;
  }
}

function installAll() {
  if (__installed) {
    return;
  }
  __installed = true;
  log('install start pid=' + Process.id + ' frida=' + (typeof Frida !== 'undefined' ? Frida.version : '?'));

  var pthreadExitAddr = modExport('libc.so', 'pthread_exit');
  if (pthreadExitAddr) {
    try {
      pthreadExit = new NativeFunction(pthreadExitAddr, 'void', ['pointer']);
    } catch (e) {
      log('pthread_exit resolve failed: ' + e);
    }
  }

  // 1) (logcat hooks removed: hooking liblog for every log call in Frida JS
  //     slowed the app's main thread badly enough to trigger input ANR)

  // 2) libc exit/_exit/__exit/abort: only intercept calls coming from the
  //    Kiwi module (caller LR inside libKwProtectSDK). Calls from Weex/JSC
  //    or other libs proceed untouched.
  ['exit', '_exit', '__exit', 'abort'].forEach(function (name) {
    var p = modExport('libc.so', name);
    if (!p) {
      return;
    }
    try {
      Interceptor.attach(p, {
        onEnter: function (args) {
          try {
            var lr = this.context.lr;
            if (inKiwiModule(lr)) {
              log('BLOCK kiwi-caller libc ' + name + '(' + (args[0] ? args[0].toInt32() : 0)
                + ') lr=' + lr + ' -> pthread_exit');
              if (pthreadExit) {
                pthreadExit(ptr(0));
              }
              while (true) { }
            }
          } catch (e) {
            log('exit hook error: ' + e);
          }
        }
      });
    } catch (e) {
      log('hook libc ' + name + ' failed: ' + e);
    }
  });

  // 3) libc kill/tgkill/syscall: block self-kill signals 9/24 (via libc symbol)
  ['kill', 'tgkill', 'syscall'].forEach(function (name) {
    var p = modExport('libc.so', name);
    if (!p) {
      return;
    }
    try {
      Interceptor.attach(p, {
        onEnter: function (args) {
          try {
            if (name === 'kill') {
              var pid = args[0].toInt32();
              var sig = args[1].toInt32();
              if (isSelfTarget(pid) && (sig === 9 || sig === 24)) {
                log('BLOCK libc kill(' + pid + ',' + sig + ')');
                args[1] = ptr(0);
              }
            } else if (name === 'tgkill') {
              var tgid = args[0].toInt32();
              var sig2 = args[2].toInt32();
              if (isSelfTarget(tgid) && (sig2 === 9 || sig2 === 24)) {
                log('BLOCK libc tgkill(self,' + sig2 + ')');
                args[2] = ptr(0);
              }
            } else if (name === 'syscall') {
              var nr = args[0].toInt32();
              if (this.context && inKiwiModule(this.context.lr)) {
                if (nr === 129 && isSelfTarget(args[1].toInt32())
                    && (args[2].toInt32() === 9 || args[2].toInt32() === 24)) {
                  log('BLOCK kiwi syscall(kill)');
                  args[2] = ptr(0);
                } else if (nr === 131 && isSelfTarget(args[1].toInt32())
                    && (args[3].toInt32() === 9 || args[3].toInt32() === 24)) {
                  log('BLOCK kiwi syscall(tgkill)');
                  args[3] = ptr(0);
                } else if (nr === 93 || nr === 94) {
                  log('BLOCK kiwi syscall(' + nr + ')');
                  if (pthreadExit) {
                    pthreadExit(ptr(0));
                  }
                  while (true) { }
                }
              }
            }
          } catch (e) { }
        }
      });
    } catch (e) {
      log('hook libc ' + name + ' failed: ' + e);
    }
  });

  // 4) hook the Kiwi raw-svc kill wrapper (module may load later; retry)
  if (!hookKillWrapper()) {
    log('libKwProtectSDK.so not loaded yet, will retry');
  }
  var ticks = 0;
  var timer = setInterval(function () {
    ticks++;
    if (!killWrapperHooked) {
      hookKillWrapper();
    }
    if (killWrapperHooked || ticks >= 150) {
      clearInterval(timer);
    }
  }, 100);

  log('install ready');
}

installAll();

try {
  rpc.exports = {
    init: function (stage, parameters) {
      installAll();
      return 'ok';
    }
  };
} catch (e) { }
