package app.checkin.auto

/**
 * One look at the Razorpay page, run in the WebView every second or so. It works out which screen
 * is showing (login, OTP, dashboard, already checked in) from what a person would see — field types,
 * placeholders and button labels — rather than from Razorpay's internal class names, so it keeps
 * working when their markup changes. It does at most one thing per call and reports what it did.
 *
 * `__CFG__` is replaced with a JSON object: email, password, otp, buttons[], dryRun, clicked, nav,
 * tries (how many times a login was already submitted), navTries (attempts to reach the Attendance page),
 * hold (a login was just submitted: wait for it instead of submitting again).
 */
internal object Script {
    /**
     * Runs before Razorpay's own code. A WebView that isn't on screen reports itself hidden and draws
     * no frames, so animations never finish and some buttons stay invisible. This makes the page
     * believe it is visible, runs animation callbacks on a timer, and turns CSS animations off.
     */
    val AWAKE = """
(function () {
  try {
    Object.defineProperty(Document.prototype, 'visibilityState', { get: function () { return 'visible'; }, configurable: true });
    Object.defineProperty(Document.prototype, 'hidden', { get: function () { return false; }, configurable: true });
    Document.prototype.hasFocus = function () { return true; };
    window.requestAnimationFrame = function (cb) { return window.setTimeout(function () { cb(performance.now()); }, 16); };
    window.cancelAnimationFrame = function (id) { window.clearTimeout(id); };
    var css = '*,*::before,*::after{animation-duration:0s!important;animation-delay:0s!important;' +
      'transition-duration:0s!important;transition-delay:0s!important}';
    var add = function () {
      if (document.getElementById('checkin-awake')) return;
      var s = document.createElement('style'); s.id = 'checkin-awake'; s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    add();
    document.addEventListener('DOMContentLoaded', add);
  } catch (e) {}
  // For the run record: what Razorpay's own code does — location requests, the requests it sends
  // (address and answer only, never what was sent), and pop-ups. The page step collects them.
  try {
    var ev = window.__ckEv = window.__ckEv || [];
    var last = '';
    var note = function (s) { if (s === last || ev.length >= 40) return; last = s; ev.push(s); };
    var path = function (u) {
      try { var x = new URL(u, location.href); return (x.host === location.host ? '' : x.host) + x.pathname; }
      catch (e) { return String(u).slice(0, 60); }
    };
    var said = function (t) {
      try {
        var j = typeof t === 'string' ? JSON.parse(t) : t;
        var m = j && (j.message || (j.error && (j.error.description || j.error.message || j.error)) || j.description || j.msg);
        return typeof m === 'string' ? m.slice(0, 120) : '';
      } catch (e) { return ''; }
    };
    var api = function (m, u) {
      m = String(m || 'GET').toUpperCase();
      return m !== 'GET' && m !== 'OPTIONS' && m !== 'HEAD' &&
        !/sentry|segment|analytics|track|collect|metric|lumberjack|clevertap|mixpanel|amplitude|hotjar|datadog|beacon|telemetry/i.test(String(u));
    };
    var g = navigator.geolocation;
    if (g) ['getCurrentPosition', 'watchPosition'].forEach(function (name) {
      var orig = g[name] && g[name].bind(g);
      if (!orig) return;
      g[name] = function (ok, fail, opts) {
        note('Razorpay asked for your location');
        return orig(function (p) {
          note('Razorpay got your location (accurate to ' + Math.round(p.coords.accuracy) + ' m)');
          if (ok) ok(p);
        }, function (e) {
          note('Razorpay could not get your location: ' + ((e && e.message) || 'error ' + (e && e.code)));
          if (fail) fail(e);
        }, opts);
      };
    });
    if (window.fetch) {
      var of = window.fetch;
      window.fetch = function (input, init) {
        var u = typeof input === 'string' ? input : (input && input.url) || String(input);
        var m = String((init && init.method) || (input && input.method) || 'GET').toUpperCase();
        var p = of.apply(this, arguments);
        if (api(m, u)) p.then(function (res) {
          if (res.ok) { note(m + ' ' + path(u) + ' -> ' + res.status); return; }
          res.clone().text().then(function (t) {
            var s = said(t); note(m + ' ' + path(u) + ' -> ' + res.status + (s ? ': ' + s : ''));
          }, function () { note(m + ' ' + path(u) + ' -> ' + res.status); });
        }, function (e) { note(m + ' ' + path(u) + ' failed: ' + e); });
        return p;
      };
    }
    var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (m, u) { this.__ck = [String(m).toUpperCase(), String(u)]; return XO.apply(this, arguments); };
    XMLHttpRequest.prototype.send = function () {
      var x = this, k = x.__ck;
      if (k && api(k[0], k[1])) x.addEventListener('loadend', function () {
        var s = '';
        if (!(x.status >= 200 && x.status < 300)) {
          try { s = said(x.responseType === '' || x.responseType === 'text' ? x.responseText : x.response); } catch (e) {}
        }
        note(k[0] + ' ' + path(k[1]) + ' -> ' + (x.status || 'no answer') + (s ? ': ' + s : ''));
      });
      return XS.apply(this, arguments);
    };
    // a page that isn't on screen can't show a pop-up: answer it and record what it said
    window.alert = function (m) { note('Pop-up: "' + String(m).slice(0, 150) + '"'); };
    window.confirm = function (m) { note('Pop-up asked "' + String(m).slice(0, 150) + '"; answered OK'); return true; };
  } catch (e) {}
})();
"""

    val STEP = """
(function (cfg) {
  var meta = {};
  var r = (function () {
  try {
    var norm = function (s) { return (s || '').toLowerCase().replace(/[^a-z]/g, ''); };
    var shown = function (el) {
      if (!el || !el.isConnected) return false;
      for (var e = el; e && e.nodeType === 1; e = e.parentElement) {
        var cs = getComputedStyle(e);
        if (cs.display === 'none' || cs.visibility === 'hidden') return false;
        if (e.getAttribute('aria-hidden') === 'true') return false;
      }
      return true;
    };
    var displayed = function (el) {
      if (!el || !el.isConnected) return false;
      for (var e = el; e && e.nodeType === 1; e = e.parentElement) if (getComputedStyle(e).display === 'none') return false;
      return true;
    };
    var enabled = function (el) { return !el.disabled && el.getAttribute('aria-disabled') !== 'true'; };
    var arr = function (list) { return Array.prototype.slice.call(list); };
    var setVal = function (el, v) {
      var proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      el.focus();
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, v);
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    };
    var submitFrom = function (el) {
      var f = el.form || (el.closest && el.closest('form'));
      if (f) { if (f.requestSubmit) f.requestSubmit(); else f.submit(); return; }
      ['keydown', 'keypress', 'keyup'].forEach(function (t) {
        el.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
      });
    };
    var label = function (el) {
      return norm(el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || el.getAttribute('title') || '');
    };
    var raw = function (el) { return (el.innerText || el.value || el.getAttribute('aria-label') || '').trim().replace(/\s+/g, ' ').slice(0, 40); };
    var attrs = function (i) {
      return [i.name, i.id, i.placeholder, i.getAttribute('autocomplete'), i.getAttribute('aria-label'),
        i.getAttribute('inputmode'), i.type].join(' ').toLowerCase();
    };
    var everything = arr(document.querySelectorAll(
      'button, a, [role="button"], [role="menuitem"], [role="tab"], [role="link"], input[type="submit"], input[type="button"]'
    )).filter(displayed);
    var clickables = everything.filter(shown);
    meta.v = clickables.length; meta.a = everything.length;
    var kind = function (el) {
      return clickables.indexOf(el) >= 0 ? 'visible button' : everything.indexOf(el) >= 0 ? 'hidden-looking button' : 'styled box';
    };
    var is = function (el, words) {
      var l = label(el);
      return words.some(function (w) { return l === w || l === w + 'now'; });
    };
    // first word wins, so earlier words in a list are preferred
    var findIn = function (list, words, all) {
      for (var k = 0; k < words.length; k++) {
        for (var j = 0; j < list.length; j++) {
          var b = list[j];
          if (is(b, [words[k]]) && (all || enabled(b))) return b;
        }
      }
      return null;
    };
    // visible buttons first; then any on the page with that exact label, because in a WebView that
    // isn't on screen some pages never finish the animation that makes their buttons visible
    var find = function (words, all) { return findIn(clickables, words, all) || findIn(everything, words, all); };
    // Check-in "buttons" that are styled boxes rather than real buttons: a short element whose own
    // text is the label and that shows a pointer cursor. Table cells are skipped, so the
    // "Check In" column of the attendance history never counts.
    var leaf = function (words) {
      var all = document.querySelectorAll('body *');
      for (var k = 0; k < words.length; k++) {
        for (var j = 0; j < all.length; j++) {
          var el = all[j];
          if (el.children.length > 3 || norm(el.textContent) !== words[k]) continue;
          if (/^(TH|TD|TR|TABLE|THEAD|TBODY|LABEL|H1|H2|H3|H4|H5|H6|OPTION|SCRIPT|STYLE|TITLE)$/.test(el.tagName)) continue;
          if (el.closest('table, thead, [role="columnheader"], [role="cell"], [role="gridcell"]')) continue;
          if (!shown(el)) continue;
          var target = el.closest('button, a, [role="button"], [onclick], [tabindex]') || el;
          if (getComputedStyle(target).cursor === 'pointer' && enabled(target)) return target;
        }
      }
      return null;
    };
    var text = ((document.body && document.body.innerText) || '').toLowerCase();

    var IN = cfg.buttons.map(norm).filter(Boolean);
    var OUT = IN.map(function (w) { return w.replace(/in$/, 'out'); });
    var inBtn = find(IN) || leaf(IN), inAny = find(IN, true), outBtn = find(OUT, true) || leaf(OUT);

    // 1. already checked in?
    var doneMatch = /checked[ -]?in (at|successfully|since)|you('ve| have) (already )?checked[ -]?in|check[ -]?in (was )?successful|clocked in at|punched in at/.exec(text);
    if ((!inAny || cfg.clicked) && (outBtn || doneMatch)) {
      if (outBtn) return { s: 'done', d: 'Razorpay now shows "' + raw(outBtn) + '"', how: 'button' };
      // quote the words around the match, so a wrong reading (e.g. an older day) is easy to spot
      var flat = text.replace(/\s+/g, ' ');
      var at = flat.indexOf(doneMatch[0]);
      return { s: 'done', d: 'Razorpay says: "…' + flat.slice(Math.max(0, at - 40), at + 60).trim() + '…"', how: 'text' };
    }

    // 2. a confirm dialog after we tapped check-in
    if (cfg.clicked) {
      var dialogs = arr(document.querySelectorAll('[role="dialog"], [role="alertdialog"], [aria-modal="true"], .modal')).filter(shown);
      var dlg = dialogs[dialogs.length - 1];
      if (dlg) {
        var ok = arr(dlg.querySelectorAll('button, [role="button"]')).filter(function (b) {
          return shown(b) && enabled(b) && (is(b, IN) || is(b, ['confirm', 'yes', 'ok', 'okay', 'submit', 'proceed', 'continue']));
        })[0];
        if (ok) { ok.click(); return { s: 'confirm', d: raw(ok) }; }
      }
    }

    // 3. the check-in button itself
    var around = function (el) {
      for (var e = el, k = 0; e && k < 5; e = e.parentElement, k++) {
        var t = (e.innerText || '').replace(/\s+/g, ' ').trim();
        if (t.length > 40 || !e.parentElement) return t.slice(0, 200);
      }
      return '';
    };
    if (inBtn) {
      var same = everything.filter(function (b) { return is(b, IN); }).length;
      var which = kind(inBtn) + (same > 1 ? ', one of ' + same + ' with that label' : '');
      inBtn.scrollIntoView({ block: 'center' });
      if (cfg.dryRun) {
        inBtn.style.outline = '4px solid #E53935';
        inBtn.style.outlineOffset = '2px';
        return { s: 'found', d: raw(inBtn), how: which };
      }
      inBtn.click();
      return { s: 'clicked', d: raw(inBtn), how: which };
    }
    if (inAny) return { s: 'disabled', d: raw(inAny), t: around(inAny) };

    // 4. login and OTP screens
    var inputs = arr(document.querySelectorAll('input, textarea')).filter(function (i) {
      return shown(i) && ['hidden', 'checkbox', 'radio', 'submit', 'button', 'file', 'search'].indexOf((i.type || '').toLowerCase()) < 0;
    });
    var pass = inputs.filter(function (i) { return (i.type || '').toLowerCase() === 'password'; })[0];
    var email = inputs.filter(function (i) {
      var t = (i.type || '').toLowerCase();
      return t === 'email' || (t !== 'password' && /e-?mail|user|login/.test(attrs(i)));
    })[0];
    if (!email && pass) email = inputs.filter(function (i) { return i !== pass && /text|email/.test((i.type || 'text').toLowerCase()); })[0];
    var otpWords = /otp|one[ -]time|verification code|verify/.test(text);
    var boxes = inputs.filter(function (i) { return i.maxLength === 1; });
    var otpField = inputs.filter(function (i) {
      return (i.type || '').toLowerCase() !== 'email' && /otp|one-time|one time|verification|\bcode\b|\bpin\b/.test(attrs(i));
    })[0];
    if (!otpField && !email && otpWords && inputs.length === 1) otpField = inputs[0];

    if (/invalid otp|incorrect otp|otp (is )?(invalid|incorrect|expired)|wrong otp/.test(text) && cfg.otp) return { s: 'bad_otp' };
    if (otpField || boxes.length >= 4) {
      if (!cfg.otp) return { s: 'otp' };
      if (boxes.length >= 4) boxes.forEach(function (b, k) { setVal(b, cfg.otp.charAt(k) || ''); });
      else setVal(otpField, cfg.otp);
      var go = find(['verify', 'verifyotp', 'verifyandproceed', 'verifyandlogin', 'submit', 'continue', 'login', 'signin', 'proceed', 'confirm', 'next']);
      if (go) go.click(); else submitFrom(otpField || boxes[boxes.length - 1]);
      return { s: 'otp_sent', how: go ? 'pressed "' + raw(go) + '" (' + kind(go) + ')' : 'submitted the form (no button found)' };
    }

    if (pass && cfg.hold) return { s: 'login_wait' };
    if (pass) {
      if (/invalid|incorrect|wrong|does ?n.t match|not match/.test(text) && /password|credential/.test(text) && cfg.tries > 0) return { s: 'bad_login' };
      if (!cfg.email || !cfg.password) return { s: 'no_creds' };
      if (email && email.value !== cfg.email) setVal(email, cfg.email);
      setVal(pass, cfg.password);
      var login = find(['login', 'signin', 'loginwithpassword', 'continue', 'next', 'submit', 'proceed']);
      if (login) login.click(); else submitFrom(pass);
      return { s: 'login', how: login ? 'pressed "' + raw(login) + '" (' + kind(login) + ')' : 'submitted the form (no button found)' };
    }
    if (email && /log ?in|sign ?in/.test(text)) {
      if (!cfg.email) return { s: 'no_creds' };
      if (email.value !== cfg.email) setVal(email, cfg.email);
      var next = find(['loginwithpassword', 'usepassword', 'continue', 'next', 'proceed', 'login', 'signin']);
      if (next) next.click(); else submitFrom(email);
      return { s: 'email', how: next ? 'pressed "' + raw(next) + '" (' + kind(next) + ')' : 'submitted the form (no button found)' };
    }

    // 5. maybe the button lives on the attendance page
    // Razorpay keeps CHECK IN on the Attendance page (left menu), not on the home dashboard. On a
    // phone that menu is folded away, so fall back to the menu link's address even when hidden.
    if (cfg.nav) {
      // most specific first, so a menu group called "Attendance" isn't toggled shut again
      var NAV = ['myattendance', 'leaveandattendance', 'leaveattendance', 'attendanceandleave', 'attendanceandleaves',
        'attendanceleave', 'leavesandattendance', 'leavesattendance', 'attendance'];
      var nav = find(NAV) || leaf(NAV);
      if (nav) { nav.click(); return { s: 'nav', d: raw(nav) }; }
      var links = arr(document.querySelectorAll('a[href]')).filter(function (a) {
        var h = a.getAttribute('href') || '';
        return /attendance/i.test(h) && !/regulari|request|report|setting|admin|approv/i.test(h) && a.href !== location.href;
      });
      if (links[0]) { location.href = links[0].href; return { s: 'nav', d: links[0].getAttribute('href') }; }
      // On a phone the side menu is only built once the menu button (top right) is tapped
      if (cfg.navTries === 0) {
        var menu = clickables.filter(function (b) {
          var a = [b.getAttribute('aria-label'), b.getAttribute('title'), b.getAttribute('class'), b.id].join(' ').toLowerCase();
          return /menu|hamburger|sidebar|side-bar|drawer|navigation|nav-toggle/.test(a) && !/user|profile|account|notif/.test(a);
        })[0];
        if (!menu) {
          // else the last icon-only button in the top bar (Razorpay: bell, initials, then the menu)
          var icons = clickables.filter(function (b) {
            var r = b.getBoundingClientRect();
            return r.top < 140 && r.width > 0 && !label(b) && enabled(b) && b.querySelector('svg, i, img, span');
          });
          menu = icons[icons.length - 1];
        }
        if (menu) { menu.click(); return { s: 'nav', d: 'the menu button' }; }
      }
      // last resort: the Attendance page's address
      if (!/attendance/i.test(location.pathname)) {
        location.href = location.origin + '/attendance';
        return { s: 'nav', d: '/attendance' };
      }
    }
    return {
      s: 'wait',
      d: location.href,
      b: clickables.map(raw).filter(Boolean).slice(0, 30).join(' | '),
      t: ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim().slice(0, 300)
    };
  } catch (e) {
    return { s: 'error', d: String(e) };
  }
  })();
  // for the run record: how much of the page counts as visible
  r.n = (meta.v || 0) + ' of ' + (meta.a || 0) + ' buttons visible, page ' + document.visibilityState;
  // what Razorpay's code did since the last look, and any message on screen (toast, alert banner)
  r.ev = (window.__ckEv || []).splice(0).join('\n');
  try {
    var msgs = Array.prototype.slice.call(document.querySelectorAll(
      '[role="alert"], [role="alertdialog"], [aria-live="assertive"], [class*="toast" i], [class*="snackbar" i], [class*="notification" i]'
    )).map(function (e) { return (e.innerText || '').replace(/\s+/g, ' ').trim(); })
      .filter(function (t, i, a) { return t && t.length < 200 && a.indexOf(t) === i; });
    r.m = msgs.join(' | ').slice(0, 240);
  } catch (e) {}
  return r;
})(__CFG__)
"""
}
