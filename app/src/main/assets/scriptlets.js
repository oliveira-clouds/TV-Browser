===set.js set-constant.js
function tvbSet(arg1 = '', arg2 = '', arg3 = '') {
    if (arg1 === '') { return; }
    function parseVal(s) {
        if (s === 'undefined') { return undefined; }
        if (s === 'null') { return null; }
        if (s === 'true') { return true; }
        if (s === 'false') { return false; }
        if (s === 'NaN') { return NaN; }
        if (s === 'Infinity') { return Infinity; }
        if (s.length >= 2 && s.charAt(0) === "'" && s.charAt(s.length - 1) === "'") {
            return s.slice(1, -1);
        }
        var n = Number(s);
        if (!isNaN(n) && s !== '') { return n; }
        return s;
    }
    var chain = arg1.split('.');
    var obj = window;
    for (var i = 0; i < chain.length - 1; i++) {
        if (obj === null || (typeof obj !== 'object' && typeof obj !== 'function')) { return; }
        var nxt = obj[chain[i]];
        if (nxt === null || (typeof nxt !== 'object' && typeof nxt !== 'function')) {
            try { obj[chain[i]] = {}; } catch (e) { return; }
            nxt = obj[chain[i]];
        }
        obj = nxt;
    }
    var prop = chain[chain.length - 1];
    var val = parseVal(arg2);
    try {
        Object.defineProperty(obj, prop, { value: val, writable: true, configurable: true });
    } catch (e) {
        try { obj[prop] = val; } catch (e2) {}
    }
}

===aopr.js abort-on-property-read.js
function tvbAopr(arg1 = '') {
    if (arg1 === '') { return; }
    var chain = arg1.split('.');
    var obj = window;
    for (var i = 0; i < chain.length - 1; i++) {
        obj = obj[chain[i]];
        if (obj === null || (typeof obj !== 'object' && typeof obj !== 'function')) { return; }
    }
    var prop = chain[chain.length - 1];
    var backing;
    try { backing = obj[prop]; } catch (e) { backing = undefined; }
    try {
        Object.defineProperty(obj, prop, {
            get: function () { throw new ReferenceError('Adblock: ' + arg1); },
            set: function (v) { backing = v; },
            configurable: true
        });
    } catch (e) {}
}

===aopw.js abort-on-property-write.js
function tvbAopw(arg1 = '') {
    if (arg1 === '') { return; }
    var chain = arg1.split('.');
    var obj = window;
    for (var i = 0; i < chain.length - 1; i++) {
        obj = obj[chain[i]];
        if (obj === null || (typeof obj !== 'object' && typeof obj !== 'function')) { return; }
    }
    var prop = chain[chain.length - 1];
    var backing;
    try { backing = obj[prop]; } catch (e) { backing = undefined; }
    try {
        Object.defineProperty(obj, prop, {
            get: function () { return backing; },
            set: function () { throw new ReferenceError('Adblock: ' + arg1); },
            configurable: true
        });
    } catch (e) {}
}

===aost.js abort-on-stack-trace.js
function tvbAost(arg1 = '', arg2 = '') {
    if (arg1 === '' || arg2 === '') { return; }
    var re = null;
    try { re = new RegExp(arg2); } catch (e) { return; }
    var chain = arg1.split('.');
    var obj = window;
    for (var i = 0; i < chain.length - 1; i++) {
        obj = obj[chain[i]];
        if (obj === null || (typeof obj !== 'object' && typeof obj !== 'function')) { return; }
    }
    var prop = chain[chain.length - 1];
    var backing;
    try { backing = obj[prop]; } catch (e) { backing = undefined; }
    function hit() {
        try { return re.test(new Error().stack || ''); } catch (e) { return false; }
    }
    try {
        Object.defineProperty(obj, prop, {
            get: function () { if (hit()) { throw new ReferenceError('Adblock'); } return backing; },
            set: function (v) { if (hit()) { throw new ReferenceError('Adblock'); } backing = v; },
            configurable: true
        });
    } catch (e) {}
}

===acs.js abort-current-script.js abort-current-inline-script.js
function tvbAcs(arg1 = '', arg2 = '', arg3 = '') {
    if (arg1 === '') { return; }
    var chain = arg1.split('.');
    var obj = window;
    for (var i = 0; i < chain.length - 1; i++) {
        obj = obj[chain[i]];
        if (obj === null || (typeof obj !== 'object' && typeof obj !== 'function')) { return; }
    }
    var prop = chain[chain.length - 1];
    var backing;
    try { backing = obj[prop]; } catch (e) { backing = undefined; }
    try {
        Object.defineProperty(obj, prop, {
            get: function () {
                if (arg2 === '') { throw new ReferenceError('Adblock'); }
                var cs = null;
                try { cs = document.currentScript; } catch (e) {}
                if (cs) {
                    var t = '';
                    try { t = cs.textContent || ''; } catch (e) {}
                    if (t && t.indexOf(arg2) !== -1) { throw new ReferenceError('Adblock'); }
                }
                return backing;
            },
            set: function (v) { backing = v; },
            configurable: true
        });
    } catch (e) {}
}

===aeld.js addEventListener-defuser.js prevent-addEventListener.js prevent-events.js
function tvbAeld(arg1 = '', arg2 = '') {
    var typeRe = null;
    try { if (arg1 !== '') { typeRe = new RegExp(arg1); } } catch (e) { return; }
    var orig = null;
    try { orig = EventTarget.prototype.addEventListener; } catch (e) { orig = null; }
    if (!orig) { return; }
    EventTarget.prototype.addEventListener = function (type, listener, opts) {
        try {
            var t = String(type);
            if (typeRe ? typeRe.test(t) : true) {
                var blocked = arg2 === '';
                if (!blocked && listener) {
                    var s = '';
                    try { s = String(listener); } catch (e) {}
                    if (s.indexOf(arg2) !== -1) { blocked = true; }
                }
                if (!blocked && arg2 !== '' && this && typeof this.matches === 'function') {
                    try { if (this.matches(arg2)) { blocked = true; } } catch (e) {}
                }
                if (blocked) { return; }
            }
        } catch (e) {}
        return orig.call(this, type, listener, opts);
    };
}

===nostif.js nost.js no-setTimeout-if.js prevent-setTimeout.js
function tvbNostif(arg1 = '', arg2 = '') {
    var srcRe = null, delayRe = null;
    try { if (arg1 !== '') { srcRe = new RegExp(arg1); } } catch (e) { return; }
    try { if (arg2 !== '' && arg2 !== '*') { delayRe = new RegExp(arg2); } } catch (e) { return; }
    var orig = window.setTimeout;
    window.setTimeout = function (fn, delay) {
        try {
            var sOk = !srcRe || srcRe.test(String(fn));
            var dOk = !delayRe || delayRe.test(String(delay === undefined ? '' : delay));
            if (sOk && dOk) { return 0; }
        } catch (e) {}
        return orig.apply(window, arguments);
    };
}

===nosiif.js nosi.js no-setInterval-if.js prevent-setInterval.js
function tvbNosiif(arg1 = '', arg2 = '') {
    var srcRe = null, delayRe = null;
    try { if (arg1 !== '') { srcRe = new RegExp(arg1); } } catch (e) { return; }
    try { if (arg2 !== '' && arg2 !== '*') { delayRe = new RegExp(arg2); } } catch (e) { return; }
    var orig = window.setInterval;
    window.setInterval = function (fn, delay) {
        try {
            var sOk = !srcRe || srcRe.test(String(fn));
            var dOk = !delayRe || delayRe.test(String(delay === undefined ? '' : delay));
            if (sOk && dOk) { return 0; }
        } catch (e) {}
        return orig.apply(window, arguments);
    };
}

===nowoif.js nowo.js no-window-open-if.js prevent-window-open.js window.open-defuser.js
function tvbNowoif(arg1 = '', arg2 = '') {
    var re = null;
    try { if (arg1 !== '') { re = new RegExp(arg1); } } catch (e) { return; }
    var fake = {
        closed: true,
        close: function () {},
        postMessage: function () {},
        focus: function () {},
        blur: function () {},
        print: function () {},
        opener: null,
        location: { href: '', replace: function () {} }
    };
    window.open = function (url) {
        try {
            var u = String(url || '');
            if (re ? re.test(u) : true) { return fake; }
        } catch (e) {}
        return null;
    };
}

===nofetchif.js no-fetch-if.js
function tvbNofetchif(arg1 = '') {
    if (typeof window.fetch !== 'function') { return; }
    var re = null;
    try { if (arg1 !== '') { re = new RegExp(arg1); } } catch (e) { return; }
    var orig = window.fetch;
    window.fetch = function (input) {
        try {
            var u = '';
            if (typeof input === 'string') { u = input; }
            else if (input && input.url) { u = String(input.url); }
            if (re ? re.test(u) : true) {
                return Promise.resolve({
                    ok: true, status: 200, statusText: 'OK', url: u, headers: {},
                    text: function () { return Promise.resolve(''); },
                    json: function () { return Promise.resolve({}); }
                });
            }
        } catch (e) {}
        return orig.apply(window, arguments);
    };
}

===noxhrif.js no-xhr-if.js
function tvbNoxhrif(arg1 = '') {
    var re = null;
    try { if (arg1 !== '') { re = new RegExp(arg1); } } catch (e) { return; }
    var XO = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (method, url) {
        try {
            var u = String(url || '');
            if (re ? re.test(u) : true) {
                var self = this;
                setTimeout(function () {
                    try {
                        self.readyState = 4;
                        self.status = 0;
                        self.responseText = '';
                        self.dispatchEvent(new Event('readystatechange'));
                        self.dispatchEvent(new Event('error'));
                        self.dispatchEvent(new Event('loadend'));
                    } catch (e) {}
                }, 1);
                return;
            }
        } catch (e) {}
        return XO.apply(this, arguments);
    };
}

===json-prune.js
function tvbJsonPrune(arg1 = '', arg2 = '', arg3 = '') {
    if (arg1 === '') { return; }
    var paths = arg1.split(/[\s,]+/).filter(function (s) { return s !== ''; });
    var except = arg2.split(/[\s,]+/).filter(function (s) { return s !== ''; });
    function prune(obj, path) {
        var parts = path.split('.');
        var cur = obj;
        for (var i = 0; i < parts.length - 1; i++) {
            if (cur === null || cur === undefined || typeof cur !== 'object') { return; }
            cur = cur[parts[i]];
        }
        if (cur !== null && cur !== undefined && typeof cur === 'object') {
            try { delete cur[parts[parts.length - 1]]; } catch (e) {}
        }
    }
    function hasExcept(obj) {
        for (var i = 0; i < except.length; i++) {
            var parts = except[i].split('.');
            var cur = obj;
            var found = true;
            for (var j = 0; j < parts.length; j++) {
                if (cur === null || cur === undefined || typeof cur !== 'object' || !(parts[j] in cur)) {
                    found = false;
                    break;
                }
                cur = cur[parts[j]];
            }
            if (found) { return true; }
        }
        return false;
    }
    var origParse = JSON.parse;
    JSON.parse = function (text, reviver) {
        var obj = origParse.apply(JSON, arguments);
        try {
            if (obj !== null && obj !== undefined && typeof obj === 'object' && !hasExcept(obj)) {
                for (var i = 0; i < paths.length; i++) { prune(obj, paths[i]); }
            }
        } catch (e) {}
        return obj;
    };
}

===noeval.js
function tvbNoeval() {
    try { window.eval = function () { return undefined; }; } catch (e) {}
    try { window.execScript = undefined; } catch (e) {}
}

===nowebrtc.js
function tvbNowebrtc() {
    try {
        if (window.RTCPeerConnection !== undefined) { window.RTCPeerConnection = undefined; }
        if (window.webkitRTCPeerConnection !== undefined) { window.webkitRTCPeerConnection = undefined; }
        if (window.mozRTCPeerConnection !== undefined) { window.mozRTCPeerConnection = undefined; }
        if (navigator.mediaDevices && navigator.mediaDevices.getUserMedia) {
            navigator.mediaDevices.getUserMedia = function () {
                return Promise.reject(new Error('Adblock'));
            };
        }
    } catch (e) {}
}

===rmnt.js remove-node-text.js
function tvbRmnt(arg1 = '', arg2 = '') {
    if (arg1 === '' || arg2 === '') { return; }
    var re = null;
    try { re = new RegExp(arg2); } catch (e) { return; }
    var running = false;
    function sweep() {
        if (running) { return; }
        running = true;
        try {
            var nodes = document.querySelectorAll(arg1);
            for (var i = 0; i < nodes.length; i++) {
                var n = nodes[i];
                var t = '';
                try { t = n.textContent || ''; } catch (e) {}
                if (t && re.test(t)) {
                    var p = n.parentNode;
                    if (p) { p.removeChild(n); }
                }
            }
        } catch (e) {}
        running = false;
    }
    sweep();
    if (typeof MutationObserver !== 'undefined') {
        try {
            new MutationObserver(sweep).observe(document, { childList: true, subtree: true });
        } catch (e) {}
    }
}

===nano-sib.js
function tvbNanoSib(arg1 = '', arg2 = '') {
    var re = null;
    try { if (arg1 !== '') { re = new RegExp(arg1); } } catch (e) { return; }
    var orig = window.setInterval;
    window.setInterval = function (fn, delay) {
        try {
            var sOk = !re || re.test(String(fn));
            if (sOk) { return 0; }
        } catch (e) {}
        return orig.apply(window, arguments);
    };
}

===nano-stb.js
function tvbNanoStb(arg1 = '', arg2 = '') {
    var re = null, dRe = null;
    try { if (arg1 !== '') { re = new RegExp(arg1); } } catch (e) { return; }
    try { if (arg2 !== '' && arg2 !== '*') { dRe = new RegExp(arg2); } } catch (e) { return; }
    var orig = window.setTimeout;
    window.setTimeout = function (fn, delay) {
        try {
            var sOk = !re || re.test(String(fn));
            var dOk = !dRe || dRe.test(String(delay === undefined ? '' : delay));
            if (sOk && dOk) { return 0; }
        } catch (e) {}
        return orig.apply(window, arguments);
    };
}

===ra.js remove-attr.js
function tvbRa(arg1 = '', arg2 = '') {
    if (arg1 === '') { return; }
    var attrs = arg1.split('|');
    var selRe = null;
    try { if (arg2 !== '') { selRe = new RegExp(arg2); } } catch (e) { return; }
    var running = false;
    function sweep() {
        if (running) { return; }
        running = true;
        try {
            var nodes = document.querySelectorAll('*');
            for (var i = 0; i < nodes.length; i++) {
                var n = nodes[i];
                if (!n.hasAttribute) { continue; }
                for (var j = 0; j < attrs.length; j++) {
                    if (!n.hasAttribute(attrs[j])) { continue; }
                    if (selRe) {
                        var s = '';
                        try { s = n.outerHTML || ''; } catch (e) {}
                        if (!selRe.test(s)) { continue; }
                    }
                    try { n.removeAttribute(attrs[j]); } catch (e) {}
                }
            }
        } catch (e) {}
        running = false;
    }
    sweep();
    if (typeof MutationObserver !== 'undefined') {
        try {
            new MutationObserver(sweep).observe(document, { childList: true, subtree: true });
        } catch (e) {}
    }
}

===nobab.js bab-defuser.js
function tvbNobab() {
    var names = ['BlockAdBlock', 'blockAdBlock', 'babasbm', 'fuckAdBlock', 'FuckAdBlock', 'AdBlockDetector'];
    for (var i = 0; i < names.length; i++) {
        try {
            Object.defineProperty(window, names[i], {
                get: function () {
                    return function () {
                        return {
                            on: function () { return this; },
                            setOption: function () { return this; },
                            detect: function () { return false; },
                            emitEvent: function () {}
                        };
                    };
                },
                set: function () {},
                configurable: true
            });
        } catch (e) {}
    }
}

===yt-player-ads.js
(function () {
    if (window.__tvbYtAds) { return; }
    // Restrito ao YouTube: se este bloco chegar a ser injetado em outro site
    // (futuro caminho de injecao), nao paga CPU de nada lá.
    var host = (location && location.hostname) || '';
    if (!/(^|\.)youtube\.com$|(^|\.)youtube-nocookie\.com$|(^|\.)youtu\.be$/.test(host)) { return; }
    window.__tvbYtAds = 1;

    // Service Worker do YouTube (sw.js): requisicoes feitas DENTRO do worker
    // nao passam nem pelos hooks desta pagina nem pelo shouldInterceptRequest
    // do WebView (furo por onde parte do trafego de ad escapava). Desarma o
    // registro e desregistra os existentes — sem SW, todo o trafego passa
    // pelo contexto da pagina, onde fetch/XHR estao interceptados (mesma
    // tese do Brave ao interceptar o Service Worker).
    try {
        var sw = navigator.serviceWorker;
        if (sw) {
            try {
                sw.register = function () {
                    return Promise.reject(new Error('tvb-adblock'));
                };
            } catch (e) {}
            if (typeof sw.getRegistrations === 'function') {
                var swSweep = function () {
                    try {
                        sw.getRegistrations().then(function (rs) {
                            for (var i = 0; i < rs.length; i++) {
                                try { rs[i].unregister(); } catch (e) {}
                            }
                        }).catch(function () {});
                    } catch (e) {}
                };
                swSweep();
                var swN = 0;
                var swIv = setInterval(function () {
                    swSweep();
                    if (++swN >= 30) { clearInterval(swIv); }
                }, 2000);
            }
        }
    } catch (e) {}

    var PRUNE = ['adPlacements', 'adSlots', 'playerAds', 'adSafetyReason', 'adBreaks',
        'adSlotRenderer', 'promotedSparklesWebRenderer', 'promotedSparklesTextSearchRenderer'];

    function dirty(o) {
        if (!o || typeof o !== 'object') { return false; }
        for (var i = 0; i < PRUNE.length; i++) {
            if (o[PRUNE[i]] !== undefined) { return true; }
        }
        return false;
    }

    // Varredura profunda com saída antecipada (mesma tese do Brave nas
    // respostas do innertube): anúncios chegam ANINHADOS em contents —
    // ex.: /next traz adSlotRenderer/adPlacements dentro de nós de
    // nível baixo — e a checagem rasa deixava a resposta inteira passar.
    function hasAd(o, depth) {
        // Alinhado ao limite do deepClean (8) — antes, um anúncio aninhado
        // em profundidade 7–8 não era detectado (hasAd desistia antes) e a
        // poda nem chegava a rodar para ele.
        if (!o || typeof o !== 'object' || depth > 8) { return false; }
        for (var i = 0; i < PRUNE.length; i++) {
            if (o[PRUNE[i]] !== undefined) { return true; }
        }
        for (var k in o) {
            if (!Object.prototype.hasOwnProperty.call(o, k)) { continue; }
            if (hasAd(o[k], depth + 1)) { return true; }
        }
        return false;
    }

    function clean(o) {
        if (!o || typeof o !== 'object') { return o; }
        for (var i = 0; i < PRUNE.length; i++) {
            try { delete o[PRUNE[i]]; } catch (e) {}
        }
        return o;
    }

    // Poda profunda: YouTube espalhou os anuncios por varias chaves aninhadas
    // (ex.: /next traz adPlacements dentro de contents). Percorre com limite
    // de profundidade para nao pesar em respostas grandes.
    function deepClean(o, depth) {
        if (!o || typeof o !== 'object' || depth > 8) { return; }
        for (var k in o) {
            if (!Object.prototype.hasOwnProperty.call(o, k)) { continue; }
            if (PRUNE.indexOf(k) !== -1) {
                try { delete o[k]; } catch (e) {}
                continue;
            }
            var v = o[k];
            if (v && typeof v === 'object') { deepClean(v, depth + 1); }
        }
    }

    function isAdUrl(u) {
        u = String(u || '');
        return u.indexOf('/pagead/') !== -1 ||
            u.indexOf('/api/stats/ads') !== -1 ||
            u.indexOf('/ptracking') !== -1 ||
            u.indexOf('/player_204') !== -1 ||
            u.indexOf('/get_midroll_info') !== -1 ||
            u.indexOf('adformat=') !== -1 ||
            u.indexOf('ad_type=') !== -1 ||
            u.indexOf('doubleclick.net') !== -1 ||
            u.indexOf('googlesyndication') !== -1 ||
            u.indexOf('googleadservices') !== -1 ||
            u.indexOf('adnxs.com') !== -1 ||
            u.indexOf('criteo.com') !== -1 ||
            u.indexOf('casalemedia.com') !== -1 ||
            u.indexOf('rubiconproject.com') !== -1 ||
            u.indexOf('pubmatic.com') !== -1 ||
            u.indexOf('openx.net') !== -1 ||
            u.indexOf('smartadserver') !== -1 ||
            u.indexOf('amazon-adsystem.com') !== -1;
    }

    var origParse = JSON.parse;

    // 1) Armadilha no document start: poda o player response na atribuicao
    //    inline do HTML (antes do player consumir)
    try {
        var ypr = window.ytInitialPlayerResponse;
        if (ypr && typeof ypr === 'object') { clean(ypr); }
        Object.defineProperty(window, 'ytInitialPlayerResponse', {
            configurable: true,
            get: function () { return ypr; },
            set: function (v) { ypr = clean(v); }
        });
    } catch (e) {}

    // 1b) ytInitialData (feed inicial, painéis ao lado do vídeo): os
    //     anúncios promovidos são podados antes de qualquer renderização —
    //     melhor que esconder por CSS, que deixa buraco no layout.
    try {
        var yd = window.ytInitialData;
        if (yd && typeof yd === 'object') { deepClean(yd, 0); }
        Object.defineProperty(window, 'ytInitialData', {
            configurable: true,
            get: function () { return yd; },
            set: function (v) {
                yd = v;
                try { deepClean(yd, 0); } catch (e) {}
            }
        });
    } catch (e) {}

    // 2) JSON.parse: poda atualizacoes do player que passarem por parse
    JSON.parse = function () {
        var o = origParse.apply(JSON, arguments);
        try { if (hasAd(o, 0)) { deepClean(o, 0); } } catch (e) {}
        return o;
    };

    // 3) fetch: bloqueia endpoints de anuncio e poda /youtubei/v1/player
    if (typeof window.fetch === 'function' && typeof Response === 'function') {
        var origFetch = window.fetch;
        window.fetch = function () {
            try {
                var inp = arguments[0];
                var u = (typeof inp === 'string') ? inp : (inp && inp.url) || '';
                if (isAdUrl(u)) { return Promise.resolve(new Response()); }
            } catch (e) {}
            var p = origFetch.apply(this, arguments);
            try {
                var inp2 = arguments[0];
                var url2 = (typeof inp2 === 'string') ? inp2 : (inp2 && inp2.url) || '';
                // Qualquer chamada innertube pode trazer anuncios aninhados
                // (player, next, browse) — poda profunda em todas.
                if (url2.indexOf('/youtubei/v1/') !== -1) {
                    return p.then(function (resp) {
                        try {
                            if (!resp || !resp.ok || !resp.clone) { return resp; }
                            return resp.clone().text().then(function (t) {
                                try {
                                    var o = origParse.call(JSON, t);
                                    if (hasAd(o, 0)) {
                                        deepClean(o, 0);
                                        return new Response(JSON.stringify(o), {
                                            status: resp.status,
                                            headers: { 'Content-Type': 'application/json' }
                                        });
                                    }
                                } catch (e) {}
                                return resp;
                            });
                        } catch (e) { return resp; }
                    });
                }
            } catch (e) {}
            return p;
        };
    }

    // 4) XHR: bloqueia endpoints de anuncio e poda a resposta do player
    try {
        var origOpen = XMLHttpRequest.prototype.open;
        XMLHttpRequest.prototype.open = function (m, u) {
            try { this.__tvbUrl = String(u || ''); } catch (e) {}
            return origOpen.apply(this, arguments);
        };
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.send = function () {
            var x = this;
            try {
                if (isAdUrl(x.__tvbUrl)) {
                    setTimeout(function () {
                        try {
                            Object.defineProperty(x, 'readyState', { value: 4, configurable: true });
                            Object.defineProperty(x, 'status', { value: 204, configurable: true });
                            if (x.onreadystatechange) { x.onreadystatechange(); }
                            if (x.onload) { x.onload(); }
                        } catch (e) {}
                    }, 1);
                    return;
                }
                if (String(x.__tvbUrl || '').indexOf('/youtubei/v1/') !== -1) {
                    x.addEventListener('readystatechange', function () {
                        try {
                            if (x.readyState !== 4) { return; }
                            // responseType 'json': o navegador ja parseou a resposta
                            // e o JSON.parse interceptado nunca ve o texto. Poda o
                            // objeto ja parseado (furo que deixava pre-roll passar)
                            if (x.responseType === 'json') {
                                if (hasAd(x.response, 0)) { deepClean(x.response, 0); }
                                return;
                            }
                            if (typeof x.responseText !== 'string') { return; }
                            var o = origParse.call(JSON, x.responseText);
                            if (hasAd(o, 0)) {
                                deepClean(o, 0);
                                var t = JSON.stringify(o);
                                Object.defineProperty(x, 'responseText', { value: t, configurable: true });
                                if (!x.responseType || x.responseType === 'text') {
                                    Object.defineProperty(x, 'response', { value: t, configurable: true });
                                }
                            }
                        } catch (e) {}
                    });
                }
            } catch (e) {}
            return origSend.apply(this, arguments);
        };
    } catch (e) {}

    // 4b) sendBeacon de anúncio (medição/impressão): o anúncio pode até
    //     escapar escondido, mas a telemetria dele não precisa sair.
    try {
        if (navigator && typeof navigator.sendBeacon === 'function') {
            var origBeacon = navigator.sendBeacon;
            navigator.sendBeacon = function (u) {
                try { if (isAdUrl(u)) { return false; } } catch (e) {}
                return origBeacon.apply(navigator, arguments);
            };
        }
    } catch (e) {}

    // 5) Rede de seguranca: poda cedo demais nos primeiros segundos (injecao
    //    tardia perde a corrida contra o script inline)
    var early = 0;
    var earlyIv = setInterval(function () {
        try {
            if (dirty(window.ytInitialPlayerResponse)) { clean(window.ytInitialPlayerResponse); }
        } catch (e) {}
        if (++early > 100) { clearInterval(earlyIv); }
    }, 60);

    // 6) Cosmetico + pular o que escapar (TV nao tem mouse para fechar)
    var SKIP = [
        '.ytp-skipAdButton',
        '.ytp-ad-skipButton',
        '.ytp-ad-skipButton-modern',
        '.ytp-ad-skip-button-modern',
        '.ytp-ad-skip-button-slot button',
        '.ytp-ad-skip-button',
        'button.ytp-skipAd',
        '.ytp-skip-ad-button-modern',
        '.ytp-ad-skip-container button'
    ];
    var HIDE = [
        '.ytp-ad-overlay-container',
        '.ytp-ad-text-overlay',
        '.ytp-ad-image-overlay',
        '.ytp-ad-message-container',
        '.ytp-ad-preview-container',
        '.ytp-ad-callout',
        '.ytp-ad-text',
        '.ytp-ad-feedback-dialog-container',
        '.ytd-player-legacy-desktop-ad',
        '.ytd-ads-engagement-panel',
        'ytd-promoted-sparkles-web-renderer',
        '.video-ads.ytp-ad-module .ytp-ad-module-text',
        '#player-ads',
        '#masthead-ad',
        'ytd-ad-slot-renderer',
        'ytd-in-feed-ad-layout-renderer',
        'ytd-promoted-sparkles-text-search-renderer',
        '.ytd-compact-promoted-video-renderer',
        '.ytp-ad-player-overlay',
        '.ytp-ad-player-overlay-layout',
        '.ytp-ad-action-interstitial',
        '.videoAdUi',
        '.ytd-player-legacy-desktop-watch-ads-renderer'
    ];

    function addStyle() {
        try {
            if (document.getElementById('__tvbYtStyle')) { return; }
            var st = document.createElement('style');
            st.id = '__tvbYtStyle';
            st.textContent = HIDE.map(function (s) {
                return s + '{display:none!important;visibility:hidden!important}';
            }).join('');
            (document.head || document.documentElement).appendChild(st);
        } catch (e) {}
    }
    addStyle();
    document.addEventListener('DOMContentLoaded', addStyle);

    // 7) Anti-adblock: o aviso "bloqueadores de anuncios violam a politica"
    // aparece quando o YouTube tenta exibir um ad e nao consegue. Remove o
    // dialogo e retoma o video — na TV nao existe clique para dispensar.
    function sweepAntiAdblock() {
        try {
            var em = document.querySelector(
                'ytd-enforcement-message-view-model,.ytd-enforcement-message-view-model');
            if (!em) { return; }
            var box = null, cur = em;
            for (var i = 0; i < 6 && cur; i++) {
                var p = cur.parentNode;
                if (!p) { break; }
                var tn = (p.tagName || '').toUpperCase();
                if (tn === 'TP-YT-PAPER-DIALOG' || tn === 'YT-POPUP-CONTAINER' ||
                    (p.id && String(p.id) === 'dialog')) { box = p; break; }
                cur = p;
            }
            var target = box || em;
            if (target && target.parentNode) { target.parentNode.removeChild(target); }
            var mp2 = document.getElementById('movie_player') ||
                document.getElementById('shorts-player');
            try { if (mp2 && mp2.playVideo) { mp2.playVideo(); } } catch (e) {}
            var v2 = document.querySelector('video.html5-main-video');
            try { if (v2 && v2.paused) { v2.play(); } } catch (e) {}
        } catch (e) {}
    }

    function tick() {
        try {
            if (dirty(window.ytInitialPlayerResponse)) { clean(window.ytInitialPlayerResponse); }
            sweepAntiAdblock();
            // A classe ad-showing so existe enquanto um anuncio esta de fato
            // tocando. Estrategia Brave: o usuario NAO ve o anuncio —
            //   1) silencia o video do anuncio na hora;
            //   2) clica no botao "Pular" assim que ele aparece;
            //   3) salta direto para o fim do video do anuncio — o evento
            //      ended encerra a secao de ad e devolve o conteudo. Repete a
            //      cada tique enquanto ad-showing: anuncio em sequencia (pod)
            //      tambem e' saltado assim que chega. Sem duracao util, 16x
            //      so para a tela nao prender.
            var mp = document.getElementById('movie_player') ||
                document.getElementById('shorts-player');
            var av = mp && mp.querySelector ? mp.querySelector('video') : null;
            if (mp && mp.classList && mp.classList.contains('ad-showing')) {
                // O botao so existe nesse estado — 1 busca dentro do player
                // em vez de varreduras do documento inteiro a cada 500 ms.
                var i, b = mp.querySelectorAll(SKIP.join(','));
                for (i = 0; i < b.length; i++) {
                    try { b[i].click(); } catch (e) {}
                }
                if (av) {
                    if (!av.__tvbAdMuted) {
                        try { av.__tvbPrevMuted = av.muted === true; } catch (e) {}
                        try { av.muted = true; } catch (e) {}
                        av.__tvbAdMuted = 1;
                    }
                    var t = av.currentTime || 0;
                    if (av.duration > 0 && isFinite(av.duration) &&
                        t < av.duration - 0.3) {
                        try { av.currentTime = av.duration - 0.3; } catch (e) {}
                    } else {
                        try { av.playbackRate = 16; } catch (e) {}
                    }
                }
            } else if (av && av.__tvbAdMuted) {
                // Anuncio acabou: devolve o audio e a velocidade normal.
                try { av.muted = av.__tvbPrevMuted === true; } catch (e) {}
                try { av.playbackRate = 1; } catch (e) {}
                av.__tvbAdMuted = 0;
            }
        } catch (e) {}
    }

    var scheduled = 0;
    function scheduleTick() {
        if (scheduled) { return; }
        scheduled = 1;
        setTimeout(function () { scheduled = 0; tick(); }, 250);
    }
    setInterval(tick, 500);
    if (typeof MutationObserver !== 'undefined') {
        try {
            new MutationObserver(scheduleTick).observe(document.documentElement || document, { childList: true, subtree: true });
        } catch (e) {}
    }
})();
