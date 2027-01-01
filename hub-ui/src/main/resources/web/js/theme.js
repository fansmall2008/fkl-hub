/**
 * theme.js — 大屏主题应用器
 *
 * 从 `/api/themes/<id>` 取得后端合并好的主题文档（已处理 extends），然后：
 *   1. 把 layout 映射成 CSS 变量 (--th-*) 与 body 开关类 (bs-hide-*)；
 *   2. 把 style 中所有 `--*` 变量写到 documentElement；
 *   3. 按链序挂载/卸载 `theme.css`（<link data-theme-css>）；
 *   4. 把 sounds 交给 SoundEngine；
 *   5. 按窗口尺寸整体等比缩放 #bsStage（基准 baseWidth × baseHeight）。
 *
 * 不执行任何来自主题的脚本。
 */
(function (global) {
    'use strict';

    var STAGE_ID = 'bsStage';

    function numOr(v, fallback) {
        var n = Number(v);
        return (v != null && v !== '' && isFinite(n)) ? n : fallback;
    }

    function clampInt(v, min, max, fallback) {
        var n = numOr(v, fallback);
        n = Math.round(n);
        if (n < min) n = min;
        if (n > max) n = max;
        return n;
    }

    function toggleClass(name, on) {
        if (!document.body) return;
        if (on) document.body.classList.add(name);
        else document.body.classList.remove(name);
    }

    function safeAspect(v, fallback) {
        if (typeof v !== 'string') return fallback;
        var s = v.trim();
        // 仅接受 "3 / 4" 或 "1.5" 之类的简单比例，防止奇怪的 CSS 注入
        if (/^\d+(\.\d+)?(\s*\/\s*\d+(\.\d+)?)?$/.test(s)) return s;
        return fallback;
    }

    var BSTheme = {
        current: null,
        currentId: 'default',
        _styleKeys: [],
        _baseW: 1920,
        _baseH: 1080,

        /** 拉取并应用主题；未知/失败时自动回退 default。 */
        apply: function (id) {
            var wanted = (id == null || id === '') ? 'default' : String(id);
            var self = this;
            return fetch('/api/themes/' + encodeURIComponent(wanted), { credentials: 'same-origin' })
                .then(function (r) {
                    if (!r.ok) throw new Error('HTTP ' + r.status);
                    return r.json();
                })
                .then(function (doc) {
                    if (!doc || typeof doc !== 'object') throw new Error('invalid theme');
                    return doc;
                })
                .catch(function (err) {
                    if (wanted !== 'default') return self.apply('default');
                    throw err;
                })
                .then(function (doc) {
                    self._applyDoc(doc);
                    return doc;
                });
        },

        _applyDoc: function (doc) {
            this.current = doc;
            this.currentId = String(doc.id || 'default');
            this._applyLayout(doc.layout || {});
            this._applyStyle(doc.style || {});
            this._applyStylesheets(doc.stylesheets || []);
            if (global.SoundEngine) global.SoundEngine.setTheme(doc.sounds || {});
            if (document.body) document.body.setAttribute('data-theme', this.currentId);
            this.updateScale();
        },

        _applyLayout: function (l) {
            var root = document.documentElement.style;
            this._baseW = clampInt(l.baseWidth, 640, 7680, 1920);
            this._baseH = clampInt(l.baseHeight, 360, 4320, 1080);

            var topbar = l.topbar || {};
            root.setProperty('--th-topbar-h', clampInt(topbar.height, 0, 240, 84) + 'px');
            toggleClass('bs-hide-topbar', topbar.visible === false);

            var platforms = l.platforms || {};
            root.setProperty('--th-platform-cols', String(clampInt(platforms.columns, 1, 12, 6)));
            root.setProperty('--th-platform-gap', clampInt(platforms.gap, 0, 160, 24) + 'px');

            var games = l.games || {};
            root.setProperty('--th-game-cols', String(clampInt(games.columns, 1, 12, 6)));
            root.setProperty('--th-game-gap', clampInt(games.gap, 0, 160, 20) + 'px');
            root.setProperty('--th-cover-aspect', safeAspect(games.coverAspect, '3 / 4'));
            toggleClass('bs-hide-card-title', games.showTitle === false);
            toggleClass('bs-hide-card-year', games.showYear === false);

            var pager = l.pager || {};
            toggleClass('bs-hide-pager', pager.visible === false);

            var detail = l.detail || {};
            root.setProperty('--th-detail-w', clampInt(detail.width, 240, 1200, 500) + 'px');
            root.setProperty('--th-desc-lines', String(clampInt(detail.descLines, 1, 30, 6)));
            toggleClass('bs-hide-detail', detail.visible === false);
            toggleClass('bs-hide-detail-title', detail.showTitle === false);
            toggleClass('bs-hide-orig', detail.showOrigTitle === false);
            toggleClass('bs-hide-desc', detail.showDesc === false);
            toggleClass('bs-hide-meta', detail.showMeta === false);

            var settings = l.settings || {};
            toggleClass('bs-hide-settings', settings.visible === false);
        },

        _applyStyle: function (style) {
            var root = document.documentElement.style;
            var i;
            for (i = 0; i < this._styleKeys.length; i++) {
                root.removeProperty(this._styleKeys[i]);
            }
            this._styleKeys = [];
            var keys = Object.keys(style || {});
            for (i = 0; i < keys.length; i++) {
                var key = keys[i];
                if (!/^--[A-Za-z0-9_-]+$/.test(key)) continue;
                var value = style[key];
                if (value == null) continue;
                root.setProperty(key, String(value));
                this._styleKeys.push(key);
            }
        },

        _applyStylesheets: function (sheets) {
            var existing = {};
            var nodes = document.querySelectorAll('link[data-theme-css]');
            var i;
            for (i = 0; i < nodes.length; i++) {
                existing[nodes[i].getAttribute('data-theme-css')] = nodes[i];
            }
            var wanted = {};
            for (i = 0; i < sheets.length; i++) {
                var s = sheets[i];
                if (s && typeof s.url === 'string' && s.url) wanted[s.url] = true;
            }
            Object.keys(existing).forEach(function (url) {
                if (!wanted[url]) {
                    var node = existing[url];
                    if (node.parentNode) node.parentNode.removeChild(node);
                }
            });
            for (i = 0; i < sheets.length; i++) {
                var sh = sheets[i];
                if (!sh || typeof sh.url !== 'string' || !sh.url || existing[sh.url]) continue;
                var link = document.createElement('link');
                link.rel = 'stylesheet';
                link.href = sh.url;
                link.setAttribute('data-theme-css', sh.url);
                link.setAttribute('data-theme-id', sh.id || '');
                document.head.appendChild(link);
            }
        },

        /** 按窗口尺寸把 #bsStage 整体等比缩放并居中。 */
        updateScale: function () {
            var stage = document.getElementById(STAGE_ID);
            if (!stage) return;
            var vw = global.innerWidth || document.documentElement.clientWidth || this._baseW;
            var vh = global.innerHeight || document.documentElement.clientHeight || this._baseH;
            var u = Math.min(vw / this._baseW, vh / this._baseH);
            if (!isFinite(u) || u <= 0) u = 1;
            var w = this._baseW * u;
            var h = this._baseH * u;
            var x = (vw - w) / 2;
            var y = (vh - h) / 2;
            stage.style.width = this._baseW + 'px';
            stage.style.height = this._baseH + 'px';
            stage.style.transform = 'translate(' + x + 'px,' + y + 'px) scale(' + u + ')';
            stage.style.setProperty('--u', String(u));
            stage.setAttribute('data-scale', u.toFixed(4));
        },

        /** 当前解析后的 layout 对象。 */
        layout: function () {
            return (this.current && this.current.layout) || {};
        },

        /** 详情区媒体偏好。 */
        mediaPrefs: function () {
            var d = this.layout().detail || {};
            return {
                media: (typeof d.media === 'string' && d.media) ? d.media : 'auto',
                videoAutoplay: d.videoAutoplay !== false,
                videoMuted: d.videoMuted !== false,
                descLines: clampInt(d.descLines, 1, 30, 6)
            };
        },

        /** 当前基础尺寸。 */
        baseSize: function () {
            return { width: this._baseW, height: this._baseH };
        }
    };

    var resizeTimer = null;
    global.addEventListener('resize', function () {
        if (resizeTimer) global.clearTimeout(resizeTimer);
        resizeTimer = global.setTimeout(function () { BSTheme.updateScale(); }, 40);
    });

    global.BSTheme = BSTheme;
})(window);
