/**
 * gamemode.js — 游戏模式核心（共享状态、工具函数、SSE、顶栏、平台视图、运行状态条、视图切换与事件分发）
 *
 * 配套模块：
 *   gamemode-scope.js    —「系统设置」视图、三层覆盖编辑模态框、本机 BIOS 管理（window.GMScope）
 *   gamemode-library.js  —「游戏库」视图与游戏详情/启动（window.GMLib）
 * 三者共享本文件暴露在 window.GM 上的状态对象 S 与工具函数。
 */
(function (global) {
    'use strict';

    var VIEW_IDS = { platforms: 'gmViewPlatforms', library: 'gmViewLibrary', systems: 'gmViewSystems' };
    var PAGE_SIZE = 48;

    function emptyLaunch() {
        return {
            launching: false, progress: '', lastError: '', origin: '', running: false,
            runningKind: null, gameId: null, gameName: '', startedAt: 0, canStop: false
        };
    }

    /* ==================== 共享状态 ==================== */

    var G = {
        state: null,
        fkConnected: false,
        wasConnected: undefined,
        config: { theme: 'default', systems: [], systemsRaw: '' },
        themeApplied: null,

        // catalog / platforms
        catalog: [],
        catalogMap: {},
        catalogLoaded: false,
        platforms: [],
        platformsLoaded: false,
        platformsConnected: false,
        platformsMsg: '',
        platformsLoading: false,
        platformsError: null,
        platformBusy: false,

        view: 'platforms',

        // 游戏库（gamemode-library.js 驱动）
        libPlatformId: null,
        libPage: 1,
        libPageSize: PAGE_SIZE,
        libTotal: 0,
        libTotalPages: 1,
        libSearch: '',
        libGames: [],
        libLoading: false,
        libError: null,
        libReq: 0,
        selectedGameId: null,
        selectedGame: null,
        selectedResolve: null,
        selectedVersionIdx: -1,
        detailLoading: false,
        detailError: null,
        detailReq: 0,

        // 系统设置（gamemode-scope.js 驱动）
        sysKey: null,
        sysFilter: '',
        sysResolve: null,
        sysBios: null,
        sysBiosError: null,
        sysLoading: false,
        sysError: null,
        sysReq: 0,
        editor: null,
        biosBusy: false,
        biosImportSystemKey: null,

        // 运行态
        launch: emptyLaunch(),
        launchDismissed: false,
        launchingName: '',

        toastTimer: null,
        searchTimer: null,
        profileTimer: null,
        eventSource: null
    };

    /* ==================== 基础工具 ==================== */

    function byId(id) {
        return document.getElementById(id);
    }

    function esc(v) {
        return String(v == null ? '' : v)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    function eqi(a, b) {
        return String(a == null ? '' : a).toLowerCase() === String(b == null ? '' : b).toLowerCase();
    }

    function t(key, vars) {
        if (global.I18n && typeof global.I18n.t === 'function') return global.I18n.t(key, vars);
        return key;
    }

    function errMsg(e) {
        if (!e) return '';
        if (typeof e === 'string') return e;
        return e.message ? String(e.message) : String(e);
    }

    /** 菜单音效（主题可通过 sounds.events 自定义节日音效；任何失败都不影响交互） */
    function playSound(name) {
        if (global.SoundEngine && typeof global.SoundEngine.play === 'function') {
            try { global.SoundEngine.play(name); } catch (e) { /* 音效不是关键路径 */ }
        }
    }

    function fetchJSON(url, opts) {
        opts = opts || {};
        var method = String(opts.method || 'GET').toUpperCase();
        var init = { method: method, credentials: 'same-origin', headers: {} };
        if (opts.headers) {
            Object.keys(opts.headers).forEach(function (k) { init.headers[k] = opts.headers[k]; });
        }
        if (opts.body !== undefined && opts.body !== null && method !== 'GET' && method !== 'HEAD') {
            if (typeof opts.body === 'string') {
                init.body = opts.body;
            } else {
                init.body = JSON.stringify(opts.body);
                if (!init.headers['Content-Type']) init.headers['Content-Type'] = 'application/json';
            }
        }
        return global.fetch(url, init).then(function (resp) {
            return resp.text().then(function (txt) {
                var data = null;
                if (txt) {
                    try { data = JSON.parse(txt); } catch (e) { data = null; }
                }
                if (!resp.ok) {
                    var msg = (data && (data.error || data.message))
                        ? String(data.error || data.message) : ('HTTP ' + resp.status);
                    var err = new Error(msg);
                    err.status = resp.status;
                    if (data && data.code) err.code = data.code;
                    err.data = data;
                    throw err;
                }
                if (data !== null) return data;
                return (txt && txt.length) ? txt : null;
            });
        });
    }

    function toast(msg, kind, ms) {
        var el = byId('gmToast');
        if (!el) return;
        el.textContent = msg || '';
        el.className = 'gm-toast' + (kind ? ' gm-toast-' + kind : '');
        if (G.toastTimer) global.clearTimeout(G.toastTimer);
        G.toastTimer = global.setTimeout(function () {
            G.toastTimer = null;
            var node = byId('gmToast');
            if (node) node.classList.add('gm-hidden');
        }, (typeof ms === 'number' && ms > 0) ? ms : 2600);
    }

    function loadingHtml(text) {
        return '<div class="gm-loading-text"><span class="gm-spinner"></span><span>' +
            esc(text || t('bs_loading')) + '</span></div>';
    }

    function setInlineState(el, text, isError, spinner) {
        if (!el) return;
        el.innerHTML = spinner
            ? '<span class="gm-spinner"></span><span>' + esc(text) + '</span>'
            : esc(text);
        el.classList.remove('gm-hidden');
        el.classList.toggle('gm-inline-error', !!isError);
    }

    function hideInlineState(el) {
        if (!el) return;
        el.classList.add('gm-hidden');
        el.innerHTML = '';
    }

    function cefQuery(action) {
        if (typeof global.cefQuery !== 'function') return false;
        try {
            global.cefQuery({
                request: JSON.stringify({ action: action }),
                onSuccess: function () { /* ignore */ },
                onFailure: function () { /* ignore */ }
            });
            return true;
        } catch (e) {
            return false;
        }
    }

    /* ==================== 覆盖层展示辅助（系统设置 / 游戏库共用） ==================== */

    function sourceLabel(src) {
        switch (src) {
            case 'game': return t('bs_source_game');
            case 'platform': return t('bs_source_platform');
            case 'system': return t('bs_source_system');
            case 'recommended':
            case 'default': return t('bs_source_default');
            case 'provider': return t('bs_source_provider');
            default: return t('bs_source_none');
        }
    }

    function srcTagHtml(src) {
        var custom = (src === 'system' || src === 'platform' || src === 'game');
        return '<span class="gm-source-tag' + (custom ? ' gm-source-custom' : '') + '">' +
            esc(sourceLabel(src)) + '</span>';
    }

    function rowHtml(keyText, valHtml, source) {
        return '<div class="gm-summary-row"><div class="gm-summary-key">' + esc(keyText) + '</div>' +
            '<div class="gm-summary-val">' + valHtml + '</div><div>' + srcTagHtml(source) + '</div></div>';
    }

    /**
     * BIOS 可用性索引：键为小写文件名，值 {local, server}。
     * local 来自 availableBios（缓存/系统目录），server 来自 serverBios（FK 服务端可下载）。
     */
    function availSet(resolve) {
        var set = {};
        function add(list, field) {
            for (var i = 0; i < (list || []).length; i++) {
                var n = String(list[i] || '').trim().toLowerCase();
                if (!n) continue;
                if (!set[n]) set[n] = { local: false, server: false };
                set[n][field] = true;
            }
        }
        add(resolve && resolve.availableBios, 'local');
        add(resolve && resolve.serverBios, 'server');
        return set;
    }

    function availState(name, avail) {
        var a = name ? (avail || {})[String(name).trim().toLowerCase()] : null;
        if (!a) return 'missing';
        if (a.local && a.server) return 'both';
        return a.local ? 'local' : 'server';
    }

    function availLabel(state) {
        switch (state) {
            case 'local': return t('bios_src_local');
            case 'server': return t('bios_src_server');
            case 'both': return t('bios_src_both');
            default: return t('bios_src_missing');
        }
    }

    function availMark(state) {
        return state === 'missing' ? '✗ ' : '✓ ';
    }

    function availTagHtml(name, avail) {
        if (!name) return '';
        var st = availState(name, avail);
        var cls = st === 'missing' ? 'gm-avail-missing'
            : (st === 'server' ? 'gm-avail-server' : (st === 'both' ? 'gm-avail-both' : 'gm-avail-ok'));
        return '<span class="gm-avail ' + cls + '">' + esc(availLabel(st)) + '</span>';
    }

    function findProfile(g, id) {
        if (!id) return null;
        var profiles = (g && g.profiles) || [];
        for (var i = 0; i < profiles.length; i++) {
            if (profiles[i] && eqi(profiles[i].id, id)) return profiles[i];
        }
        return null;
    }

    function defaultBiosLabel(g) {
        var type = String((g && g.type) || 'one').toLowerCase();
        if (type === 'one') return g.defaultFile || '';
        if (type === 'profile') {
            var p = findProfile(g, g.defaultProfile);
            if (p) return p.title || p.id || g.defaultProfile || '';
            return g.defaultProfile || '';
        }
        return '';
    }

    function splitCsv(s) {
        var out = [];
        String(s == null ? '' : s).split(',').forEach(function (part) {
            var v = part.trim();
            if (v) out.push(v);
        });
        return out;
    }

    function biosItemsChips(list, avail) {
        var out = '';
        for (var i = 0; i < (list || []).length; i++) {
            var f = list[i];
            if (!f) continue;
            out += '<span class="gm-spec-chip">' + esc(f) + availTagHtml(f, avail) + '</span>';
        }
        return out;
    }

    function effectiveBiosHtml(g, avail) {
        var eff = (g && g.effective) || '';
        var type = String((g && g.type) || 'one').toLowerCase();
        var defHtml = '<span class="gm-muted">' + esc(t('bs_bios_default')) + '</span>';
        if (type === 'profile') {
            var pid = eff || g.defaultProfile || '';
            var prof = findProfile(g, pid);
            if (prof) {
                var items = (prof.items || []).concat(prof.optionalItems || []);
                return esc(prof.title || prof.id) + (items.length ? ' — ' + biosItemsChips(items, avail) : '');
            }
            return pid ? esc(pid) : defHtml;
        }
        if (type === 'one') {
            if (eff) return esc(eff) + ' ' + availTagHtml(eff, avail);
            if (g.defaultFile) {
                return esc(t('bs_bios_default')) + ' · ' + esc(g.defaultFile) + ' ' + availTagHtml(g.defaultFile, avail);
            }
            return defHtml;
        }
        if (type === 'multi') {
            var list = splitCsv(eff);
            if (list.length) {
                return list.map(function (f) { return esc(f) + ' ' + availTagHtml(f, avail); }).join('，');
            }
            return defHtml;
        }
        if (type === 'all') {
            return biosItemsChips(g.items || [], avail) || defHtml;
        }
        return eff ? esc(eff) : defHtml;
    }

    function coreShortName(c) {
        if (!c) return '';
        if (c.coreName && String(c.coreName).trim()) return String(c.coreName).trim();
        if (c.coreId) return String(c.coreId);
        return String(c.displayName || '');
    }

    function coreDisplayName(cands, coreId) {
        for (var i = 0; i < (cands || []).length; i++) {
            var c = cands[i];
            if (c && eqi(c.coreId, coreId)) {
                var extra = (c.coreName && !eqi(c.coreName, coreId)) ? ' (' + c.coreName + ')' : '';
                return coreId + extra;
            }
        }
        return coreId;
    }

    function effectiveCoreText(r) {
        var core = (r && r.core) || {};
        if (!core.effective) return t('bs_core_missing');
        return coreDisplayName(core.candidates || [], core.effective);
    }

    /* ==================== 状态 / 配置 / 运行态 ==================== */

    function updateFkBadge(connected) {
        var badge = byId('gmFkBadge'), dot = byId('gmFkDot'), text = byId('gmFkText');
        if (badge) badge.className = 'gm-badge ' + (connected ? 'gm-badge-success' : 'gm-badge-danger');
        if (dot) dot.className = 'gm-dot ' + (connected ? 'gm-dot-success' : 'gm-dot-danger');
        if (text) text.textContent = connected ? t('bs_fk_connected') : t('bs_fk_disconnected');
    }

    function updateRaBadge(found) {
        var badge = byId('gmRaBadge'), dot = byId('gmRaDot'), text = byId('gmRaText');
        if (badge) badge.className = 'gm-badge ' + (found ? 'gm-badge-success' : 'gm-badge-warning');
        if (dot) dot.className = 'gm-dot ' + (found ? 'gm-dot-success' : 'gm-dot-warning');
        if (text) text.textContent = found ? t('gm_ra_ready') : t('gm_ra_missing');
    }

    function refreshState() {
        return fetchJSON('/api/state').then(function (d) {
            applyState(d);
            return d;
        }).catch(function (e) {
            applyState({
                version: '',
                fk: { connected: false, state: 'UNKNOWN', message: errMsg(e) },
                config: { theme: 'default', systems: [], systemsRaw: '' },
                retroArch: { found: false },
                launch: emptyLaunch()
            });
        });
    }

    function applyState(s) {
        if (!s || typeof s !== 'object') return;
        G.state = s;
        var fk = s.fk || {};
        var connected = !!fk.connected;
        var was = G.wasConnected;
        G.fkConnected = connected;
        G.wasConnected = connected;

        updateFkBadge(connected);
        updateRaBadge(!!(s.retroArch && s.retroArch.found));

        if (s.config) applyConfig(s.config);
        if (s.launch) applyLaunch(s.launch);

        var disc = byId('gmDisconnected');
        var main = byId('gmMain');
        if (!connected) {
            var msgEl = byId('gmDisconnectedMsg');
            if (msgEl) msgEl.textContent = fk.message ? String(fk.message) : '';
            var openBtn = byId('gmOpenHubSettings');
            if (openBtn) openBtn.classList.toggle('gm-hidden', typeof global.cefQuery !== 'function');
            if (disc) disc.classList.remove('gm-hidden');
            if (main) main.classList.add('gm-hidden');
        } else {
            if (disc) disc.classList.add('gm-hidden');
            if (main) main.classList.remove('gm-hidden');
            if (was !== true) {
                loadCatalog();
                loadPlatforms();
            }
        }
    }

    function normalizeConfig(cfg) {
        cfg = cfg || {};
        return {
            theme: (cfg.theme == null || cfg.theme === '') ? 'default' : String(cfg.theme),
            systems: Array.isArray(cfg.systems) ? cfg.systems.map(String) : [],
            systemsRaw: cfg.systemsRaw == null ? '' : String(cfg.systemsRaw)
        };
    }

    function systemsAllowPlatform(p) {
        var sys = G.config.systems || [];
        if (sys.length === 0) return true;
        if (sys.indexOf('__none__') >= 0) return false;
        var key = (p && p.systemKey) ? String(p.systemKey) : '';
        return !!key && sys.indexOf(key) >= 0;
    }

    function syncPlatformEnabled() {
        for (var i = 0; i < G.platforms.length; i++) {
            var p = G.platforms[i];
            if (p) p.enabled = !!p.supported && systemsAllowPlatform(p);
        }
    }

    function applyConfig(cfg) {
        if (!cfg || typeof cfg !== 'object') return;
        var next = normalizeConfig(cfg);
        G.config = next;
        if (next.theme !== G.themeApplied && global.BSTheme && typeof global.BSTheme.apply === 'function') {
            G.themeApplied = next.theme;
            try {
                var pr = global.BSTheme.apply(next.theme);
                if (pr && typeof pr.catch === 'function') pr.catch(function () { /* 主题失败回退默认 */ });
            } catch (e) { /* ignore */ }
        }
        syncPlatformEnabled();
        if (G.view === 'platforms' && G.platforms.length && !G.platformsLoading) renderPlatforms();
    }

    function normalizeLaunch(ls) {
        ls = ls || {};
        return {
            launching: !!ls.launching,
            progress: ls.progress == null ? '' : String(ls.progress),
            lastError: ls.lastError == null ? '' : String(ls.lastError),
            origin: ls.origin == null ? '' : String(ls.origin),
            running: !!ls.running,
            runningKind: ls.runningKind || null,
            gameId: ls.gameId == null ? null : ls.gameId,
            gameName: ls.gameName == null ? '' : String(ls.gameName),
            startedAt: ls.startedAt == null ? 0 : Number(ls.startedAt),
            canStop: !!ls.canStop
        };
    }

    function applyLaunch(ls) {
        var prev = G.launch || emptyLaunch();
        var next = normalizeLaunch(ls);
        G.launch = next;
        if (!next.lastError || next.lastError !== prev.lastError) G.launchDismissed = false;
        if (next.running && next.gameName) G.launchingName = next.gameName;
        if (!next.launching && !next.running && !next.lastError) G.launchingName = '';
        renderLaunchBar();
        if (global.GMLib && typeof global.GMLib.refreshDetailActions === 'function') {
            global.GMLib.refreshDetailActions();
        }
    }

    function renderLaunchBar() {
        var bar = byId('gmLaunchBar');
        if (!bar) return;
        var ls = G.launch || emptyLaunch();
        var dot = byId('gmLaunchDot'), title = byId('gmLaunchTitle'), prog = byId('gmLaunchProgress');
        var track = byId('gmLaunchTrack'), fill = byId('gmLaunchFill');
        var stopBtn = byId('gmLaunchStop'), dismissBtn = byId('gmLaunchDismiss');
        var showError = !ls.launching && !ls.running && !!ls.lastError && !G.launchDismissed;
        if (!ls.launching && !ls.running && !showError) {
            bar.classList.add('gm-hidden');
            bar.classList.remove('gm-launch-error');
            return;
        }
        bar.classList.remove('gm-hidden');
        bar.classList.toggle('gm-launch-error', showError);
        if (dot) {
            dot.className = 'gm-launch-dot' +
                (showError ? ' gm-dot-error' : ((ls.running && !ls.launching) ? ' gm-dot-running' : ''));
        }
        if (showError) {
            if (title) title.textContent = t('bs_launch_failed') + (ls.gameName ? '：' + ls.gameName : '');
            if (prog) { prog.textContent = ls.lastError; prog.classList.remove('gm-hidden'); }
            if (track) track.classList.add('gm-hidden');
        } else if (ls.launching) {
            var busyName = G.launchingName || ls.gameName || '';
            if (title) title.textContent = t('bs_launching') + (busyName ? '：' + busyName : '');
            if (ls.progress) { prog.textContent = ls.progress; prog.classList.remove('gm-hidden'); }
            else prog.classList.add('gm-hidden');
            if (track) track.classList.remove('gm-hidden');
            if (fill) { fill.classList.remove('gm-fill-done'); fill.style.width = ''; }
        } else {
            var runName = ls.gameName || G.launchingName || '';
            if (title) {
                title.textContent = ls.runningKind === 'local'
                    ? t('bs_launch_local_running', { name: runName })
                    : t('gm_running_name', { name: runName });
            }
            if (prog) prog.classList.add('gm-hidden');
            if (track) track.classList.add('gm-hidden');
        }
        if (stopBtn) stopBtn.classList.toggle('gm-hidden', !ls.canStop);
        if (dismissBtn) dismissBtn.classList.toggle('gm-hidden', !showError);
    }

    function stopGame() {
        fetchJSON('/api/launch/stop', { method: 'POST' }).then(function (res) {
            var stopped = !(res && res.stopped === false);
            toast(t('bs_stop_requested'), stopped ? 'success' : 'error');
            playSound(stopped ? 'back' : 'error');
            if (res && res.stopped === false) {
                fetchJSON('/api/launch/status').then(function (s) {
                    if (s) applyLaunch(s);
                }).catch(function () { /* ignore */ });
            }
        }).catch(function (e) {
            playSound('error');
            toast(t('bs_stop_game') + ': ' + errMsg(e), 'error');
        });
    }

    function launchSelected() {
        var game = G.selectedGame;
        if (!game) return;
        var id = game.id != null ? game.id : G.selectedGameId;
        if (id == null) return;
        var version = selectedVersionFormat();
        var body = { gameId: id };
        if (version) body.version = version;
        G.launchingName = game.translatedName || game.name || ('#' + id);
        playSound('launch');
        fetchJSON('/api/launch', { method: 'POST', body: body }).then(function () {
            toast(t('gm_launch_requested', { name: G.launchingName }), 'success');
        }).catch(function (e) {
            G.launchingName = '';
            playSound('error');
            toast(t('bs_launch_failed') + ': ' + errMsg(e), 'error');
        });
    }

    /** 当前选中版本对应的 format；默认版本/无版本时返回空串（表示由后端取默认）。 */
    function selectedVersionFormat() {
        var g = G.selectedGame;
        if (!g || !Array.isArray(g.versions)) return '';
        var idx = G.selectedVersionIdx;
        if (idx == null || idx < 0 || idx >= g.versions.length) return '';
        var v = g.versions[idx];
        return (v && v.format) ? String(v.format) : '';
    }

    /* ==================== 目录（系统）与平台 ==================== */

    function loadCatalog() {
        return fetchJSON('/api/catalog').then(function (d) {
            var list = (d && Array.isArray(d.systems)) ? d.systems : [];
            G.catalog = list;
            G.catalogMap = {};
            for (var i = 0; i < list.length; i++) {
                if (list[i] && list[i].key) G.catalogMap[list[i].key] = list[i];
            }
            G.catalogLoaded = true;
            if (G.view === 'platforms' && G.platforms.length && !G.platformsLoading) renderPlatforms();
            if (G.view === 'systems' && global.GMScope) global.GMScope.onCatalogUpdated();
        }).catch(function () {
            G.catalogLoaded = false;
        });
    }

    function findPlatform(id) {
        for (var i = 0; i < G.platforms.length; i++) {
            if (G.platforms[i] && String(G.platforms[i].id) === String(id)) return G.platforms[i];
        }
        return null;
    }

    function allSystemKeys() {
        var out = [], seen = {};
        G.catalog.forEach(function (s) {
            if (s && s.fkMapped && s.key && !seen[s.key]) { seen[s.key] = true; out.push(String(s.key)); }
        });
        G.platforms.forEach(function (p) {
            var k = (p && p.systemKey) ? String(p.systemKey) : '';
            if (k && !seen[k]) { seen[k] = true; out.push(k); }
        });
        return out;
    }

    function loadPlatforms() {
        G.platformsLoading = true;
        G.platformsError = null;
        renderPlatforms();
        return fetchJSON('/api/platforms').then(function (d) {
            G.platformsLoading = false;
            G.platformsLoaded = true;
            G.platformsConnected = !!(d && d.connected);
            G.platformsMsg = (d && d.message) ? String(d.message) : '';
            var list = (d && Array.isArray(d.platforms)) ? d.platforms : [];
            for (var i = 0; i < list.length; i++) {
                var p = list[i];
                if (p) p.enabled = !!p.supported && systemsAllowPlatform(p);
            }
            G.platforms = list;
            renderPlatforms();
            if (G.view === 'library' && global.GMLib) global.GMLib.onPlatformsUpdated();
        }).catch(function (e) {
            G.platformsLoading = false;
            G.platformsLoaded = true;
            G.platformsError = errMsg(e);
            G.platforms = [];
            G.platformsConnected = false;
            renderPlatforms();
        });
    }

    function platformSourceBadge(p) {
        var src = String((p && p.systemSource) || 'none');
        var label, cls = 'gm-badge';
        if (src === 'override') { label = t('gm_system_manual'); cls += ' gm-badge-accent'; }
        else if (src === 'fk') { label = t('gm_system_fk'); }
        else if (src === 'auto') { label = t('gm_system_auto_matched'); }
        else { label = t('gm_system_unmatched'); cls += ' gm-badge-muted'; }
        return '<span class="' + cls + '">' + esc(label) + '</span>';
    }

    function platformStatusBadge(p) {
        if (!p || !p.supported) {
            return '<span class="gm-badge gm-badge-muted">' + esc(t('bs_unsupported_system')) + '</span>';
        }
        if (!p.playable) {
            return '<span class="gm-badge gm-badge-warning">' + esc(t('bs_core_missing')) + '</span>';
        }
        return '<span class="gm-badge gm-badge-success">' + esc(t('bs_platform_playable')) + '</span>';
    }

    function systemSelectHtml(p) {
        var selected = (p && p.overrideSystemKey) ? String(p.overrideSystemKey) : '';
        var autoLabel = t('gm_system_auto');
        if (p && p.systemKey && (p.systemSource === 'auto' || p.systemSource === 'fk')) {
            autoLabel += ' · ' + (p.systemName || p.systemKey);
        }
        var opts = ['<option value="">' + esc(autoLabel) + '</option>'];
        var found = false;
        var list = G.catalog.slice().sort(function (a, b) {
            return String((a && (a.name || a.key)) || '').localeCompare(String((b && (b.name || b.key)) || ''));
        });
        for (var i = 0; i < list.length; i++) {
            var s = list[i];
            if (!s || !s.fkMapped || !s.key) continue;
            if (s.key === selected) found = true;
            opts.push('<option value="' + esc(s.key) + '"' + (s.key === selected ? ' selected' : '') + '>' +
                esc((s.name || s.key) + ' (' + s.key + ')') + '</option>');
        }
        if (selected && !found) {
            opts.push('<option value="' + esc(selected) + '" selected>' + esc(selected) + '</option>');
        }
        return '<select class="gm-select" data-action="platform-system" data-id="' + esc(p ? p.id : '') + '"' +
            (G.platformBusy ? ' disabled' : '') + '>' + opts.join('') + '</select>';
    }

    function platformCardHtml(p) {
        var id = p.id;
        var name = p.name || ('#' + id);
        var initial = (String(name).trim().charAt(0) || '?').toUpperCase();
        var cardCls = 'gm-platform-card' + (p.enabled ? '' : ' gm-platform-disabled');
        var icon = '<div class="gm-platform-icon">' + esc(initial) +
            (p.iconUrl ? '<img src="' + esc(p.iconUrl) + '" alt="" loading="lazy">' : '') + '</div>';
        var sub = (p.gameCount != null ? p.gameCount : 0) + ' ' + t('bs_games_unit');
        var switchDisabled = (!p.supported || G.platformBusy) ? ' disabled' : '';
        return '<div class="' + cardCls + '" data-platform-id="' + esc(id) + '">' +
            '<div class="gm-platform-head">' + icon +
                '<div class="gm-platform-titles">' +
                    '<div class="gm-platform-name" title="' + esc(name) + '">' + esc(name) + '</div>' +
                    '<div class="gm-platform-sub">' + esc(sub) + '</div>' +
                '</div>' +
            '</div>' +
            '<div class="gm-platform-tags">' + platformSourceBadge(p) + platformStatusBadge(p) + '</div>' +
            '<div class="gm-platform-system-row"><label>' + esc(t('gm_platform_system')) + '</label>' +
                systemSelectHtml(p) + '</div>' +
            '<div class="gm-platform-foot">' +
                '<label class="gm-switch"' + (p.supported ? '' : ' title="' + esc(t('bs_unsupported_system')) + '"') + '>' +
                    '<input type="checkbox" data-action="platform-enabled" data-id="' + esc(id) + '"' +
                        (p.enabled ? ' checked' : '') + switchDisabled + '>' +
                    '<span class="gm-switch-track"></span>' +
                    '<span>' + esc(p.enabled ? t('gm_platform_enabled') : t('gm_platform_disabled')) + '</span>' +
                '</label>' +
                '<button type="button" class="gm-btn gm-btn-primary gm-btn-sm" data-action="open-platform" data-id="' +
                    esc(id) + '"' + (p.supported ? '' : ' disabled') + '>' + esc(t('gm_enter_library')) + '</button>' +
            '</div>' +
        '</div>';
    }

    function renderPlatforms() {
        var grid = byId('gmPlatformGrid');
        var stateEl = byId('gmPlatformsState');
        if (!grid) return;
        if (!G.platformsLoaded && !G.platformsLoading && !G.platformsError) return;
        if (G.platformsLoading) {
            grid.innerHTML = '';
            setInlineState(stateEl, t('bs_loading'), false, true);
            return;
        }
        if (G.platformsError) {
            grid.innerHTML = '';
            setInlineState(stateEl, t('bs_load_failed') + ': ' + G.platformsError, true);
            return;
        }
        if (!G.platformsConnected && G.platformsMsg) {
            grid.innerHTML = '';
            setInlineState(stateEl, G.platformsMsg, true);
            return;
        }
        if (!G.platforms.length) {
            grid.innerHTML = '';
            setInlineState(stateEl, t('gm_platforms_empty'), false);
            return;
        }
        hideInlineState(stateEl);
        grid.innerHTML = G.platforms.map(platformCardHtml).join('');
    }

    function setPlatformSystem(platformId, systemKey) {
        if (G.platformBusy) return;
        G.platformBusy = true;
        renderPlatforms();
        if (G.view === 'library' && global.GMLib) global.GMLib.rerenderAll();
        fetchJSON('/api/platform-systems', {
            method: 'PUT',
            body: { platformId: platformId, systemKey: systemKey || '' }
        }).then(function () {
            G.platformBusy = false;
            toast(t('bs_inherit_saved'), 'success');
            loadPlatforms();
        }).catch(function (e) {
            G.platformBusy = false;
            toast(errMsg(e), 'error');
            renderPlatforms();
            if (G.view === 'library' && global.GMLib) global.GMLib.rerenderAll();
        });
    }

    function togglePlatform(id, checked) {
        if (G.platformBusy) return;
        var p = findPlatform(id);
        if (!p || !p.supported) { renderPlatforms(); return; }
        var key = p.systemKey ? String(p.systemKey) : '';
        if (!key) { renderPlatforms(); return; }
        var allKeys = allSystemKeys();
        var current = G.config.systems || [];
        var active = current.filter(function (k) { return k !== '__none__'; });
        var noneSentinel = current.indexOf('__none__') >= 0;
        var set;
        if (active.length) set = active.slice();
        else if (noneSentinel) set = [];
        else set = allKeys.slice();
        if (checked) {
            if (set.indexOf(key) < 0) set.push(key);
        } else {
            set = set.filter(function (k) { return k !== key; });
        }
        var payload;
        if (!set.length) {
            payload = ['__none__'];
        } else if (allKeys.length && allKeys.every(function (k) { return set.indexOf(k) >= 0; })) {
            payload = [];
        } else {
            payload = allKeys.filter(function (k) { return set.indexOf(k) >= 0; })
                .concat(set.filter(function (k) { return allKeys.indexOf(k) < 0; }));
        }
        G.platformBusy = true;
        renderPlatforms();
        fetchJSON('/api/config', { method: 'PUT', body: { systems: payload } }).then(function (d) {
            G.platformBusy = false;
            if (d) applyConfig(d);
            toast(t('bs_platforms_saved'), 'success');
            loadPlatforms();
        }).catch(function (e) {
            G.platformBusy = false;
            toast(errMsg(e), 'error');
            renderPlatforms();
        });
    }

    /* ==================== 视图切换 ==================== */

    function setView(view) {
        if (!VIEW_IDS[view]) view = 'platforms';
        G.view = view;
        Object.keys(VIEW_IDS).forEach(function (v) {
            var el = byId(VIEW_IDS[v]);
            if (el) el.classList.toggle('gm-hidden', v !== view);
        });
        var tabBtns = document.querySelectorAll('#gmTabs [data-tab]');
        for (var i = 0; i < tabBtns.length; i++) {
            var on = tabBtns[i].getAttribute('data-tab') === view;
            tabBtns[i].classList.toggle('gm-tab-active', on);
            tabBtns[i].setAttribute('aria-selected', on ? 'true' : 'false');
        }
        if (view === 'systems') {
            if (global.GMScope) global.GMScope.enter();
        } else if (view === 'library') {
            if (global.GMLib) global.GMLib.enter();
        } else if (!G.platforms.length && !G.platformsLoading && G.platformsLoaded) {
            loadPlatforms();
        } else if (!G.platformsLoaded && !G.platformsLoading && G.fkConnected) {
            loadPlatforms();
        }
    }

    /* ==================== Profile 刷新（覆盖层保存后） ==================== */

    function onProfileChanged() {
        if (G.view === 'library' && global.GMLib) global.GMLib.refreshSelected();
        else if (G.view === 'systems' && global.GMScope) global.GMScope.refresh();
    }

    function scheduleProfileRefresh() {
        if (G.profileTimer) global.clearTimeout(G.profileTimer);
        G.profileTimer = global.setTimeout(function () {
            G.profileTimer = null;
            onProfileChanged();
        }, 120);
    }

    /* ==================== SSE ==================== */

    function parseEvent(ev) {
        try { return JSON.parse(ev.data); } catch (e) { return null; }
    }

    function connectEvents() {
        if (typeof global.EventSource !== 'function') return;
        if (G.eventSource) {
            try { G.eventSource.close(); } catch (e) { /* ignore */ }
            G.eventSource = null;
        }
        try {
            G.eventSource = new global.EventSource('/api/events', { withCredentials: true });
        } catch (e) {
            G.eventSource = null;
            return;
        }
        G.eventSource.addEventListener('state', function (ev) {
            var d = parseEvent(ev);
            if (d) applyState(d);
        });
        G.eventSource.addEventListener('config', function (ev) {
            var d = parseEvent(ev);
            if (d) applyConfig(d);
        });
        G.eventSource.addEventListener('launch', function (ev) {
            var d = parseEvent(ev);
            if (d) applyLaunch(d);
        });
        G.eventSource.addEventListener('profile', function () {
            scheduleProfileRefresh();
        });
        G.eventSource.addEventListener('platforms', function () {
            if (!G.fkConnected) return;
            loadCatalog();
            loadPlatforms();
        });
        G.eventSource.onerror = function () { /* EventSource 自动重连 */ };
    }

    /* ==================== 多语言 ==================== */

    function applyLangUi() {
        if (global.I18n && typeof global.I18n.apply === 'function') global.I18n.apply(document);
        var lang = (global.I18n && typeof global.I18n.getCurrentLanguage === 'function')
            ? global.I18n.getCurrentLanguage() : 'zh-CN';
        var btn = byId('gmLangBtn');
        if (btn) {
            btn.textContent = lang === 'en-US' ? 'EN' : (lang === 'ja-JP' ? '日' : '中');
            btn.title = t('bs_switch_language');
        }
        updateFkBadge(G.fkConnected);
        if (G.state && G.state.retroArch) updateRaBadge(!!G.state.retroArch.found);
        renderLaunchBar();
        renderPlatforms();
        if (global.GMScope && typeof global.GMScope.rerenderAll === 'function') global.GMScope.rerenderAll();
        if (global.GMScope && typeof global.GMScope.rerenderEditor === 'function') global.GMScope.rerenderEditor();
        if (global.GMLib && typeof global.GMLib.rerenderAll === 'function') global.GMLib.rerenderAll();
    }

    function switchLang() {
        if (global.I18n && typeof global.I18n.cycleLanguage === 'function') global.I18n.cycleLanguage();
        applyLangUi();
    }

    /* ==================== 事件分发 ==================== */

    function closestAction(el, attr) {
        while (el && el !== document) {
            if (el.getAttribute && el.getAttribute(attr)) return el;
            el = el.parentNode;
        }
        return null;
    }

    function onClick(ev) {
        var el = closestAction(ev.target, 'data-action');
        if (!el) return;
        var action = el.getAttribute('data-action');
        if (action !== 'launch-game' && action !== 'stop-game') {
            playSound((action === 'switch-tab' || action === 'switch-lang') ? 'toggle' : 'click');
        }
        switch (action) {
            case 'switch-tab': {
                var tab = el.getAttribute('data-tab') || 'platforms';
                if (tab !== G.view) setView(tab);
                break;
            }
            case 'switch-lang': switchLang(); break;
            case 'refresh-platforms':
                refreshState();
                loadCatalog();
                loadPlatforms();
                break;
            case 'retry-fk':
                refreshState();
                if (G.fkConnected) { loadCatalog(); loadPlatforms(); }
                break;
            case 'open-hub-settings': cefQuery('openSettings'); break;
            case 'open-platform':
                if (!el.disabled && global.GMLib) global.GMLib.openLibrary(el.getAttribute('data-id'));
                break;
            case 'back-platforms': setView('platforms'); break;
            case 'launch-game': launchSelected(); break;
            case 'stop-game': stopGame(); break;
            case 'launch-dismiss':
                G.launchDismissed = true;
                renderLaunchBar();
                break;
            case 'select-game':
                if (global.GMLib) global.GMLib.selectGame(el.getAttribute('data-id'));
                break;
            case 'game-page':
                if (global.GMLib) global.GMLib.changePage(el.getAttribute('data-page') === 'next' ? 1 : -1);
                break;
            case 'open-game-scope':
                if (global.GMLib) global.GMLib.openGameScope();
                break;
            case 'open-platform-scope':
                if (global.GMLib) global.GMLib.openPlatformScope(el.getAttribute('data-id'));
                break;
            case 'select-system':
            case 'open-system-scope':
            case 'system-layer-clear':
            case 'bios-import':
            case 'bios-delete':
            case 'modal-close':
            case 'scope-clear':
            case 'scope-save':
                if (global.GMScope) global.GMScope.onAction(action, el);
                break;
            default:
                break;
        }
    }

    function onChange(ev) {
        var target = ev.target;
        if (!target || !target.getAttribute) return;
        if (target.id === 'gmBiosFile') {
            if (global.GMScope) global.GMScope.onBiosFileChosen();
            return;
        }
        if (target.getAttribute('data-draft')) {
            if (global.GMScope) global.GMScope.onDraftEvent(target);
            return;
        }
        var action = target.getAttribute('data-action');
        if (action === 'platform-system') {
            playSound('toggle');
            setPlatformSystem(target.getAttribute('data-id'), target.value || '');
        } else if (action === 'platform-enabled') {
            playSound('toggle');
            togglePlatform(target.getAttribute('data-id'), !!target.checked);
        } else if (target.getAttribute('data-input') === 'game-version') {
            playSound('click');
            if (global.GMLib) global.GMLib.setVersionIndex(target.value);
        }
    }

    function onInput(ev) {
        var target = ev.target;
        if (!target || !target.getAttribute) return;
        if (target.getAttribute('data-draft')) {
            if (global.GMScope) global.GMScope.onDraftEvent(target);
            return;
        }
        var input = target.getAttribute('data-input');
        if (input === 'game-search') {
            if (G.searchTimer) global.clearTimeout(G.searchTimer);
            var val = target.value || '';
            G.searchTimer = global.setTimeout(function () {
                G.searchTimer = null;
                if (global.GMLib) global.GMLib.setSearch(val);
            }, 300);
        } else if (input === 'system-search') {
            if (global.GMScope) global.GMScope.setFilter(target.value || '');
        }
    }

    function onKeyDown(ev) {
        if (ev.key !== 'Escape' && ev.keyCode !== 27) return;
        if (global.GMScope && typeof global.GMScope.escClose === 'function') global.GMScope.escClose();
    }

    function onImgError(ev) {
        var el = ev.target;
        if (!el || !el.tagName || el.tagName !== 'IMG' || !el.closest) return;
        if (el.closest('.gm-cover') || el.closest('.gm-platform-icon') || el.closest('.gm-detail-cover')) {
            el.classList.add('gm-img-broken');
        }
    }

    function bindEvents() {
        document.addEventListener('click', onClick, false);
        document.addEventListener('change', onChange, false);
        document.addEventListener('input', onInput, false);
        document.addEventListener('keydown', onKeyDown, false);
        document.addEventListener('error', onImgError, true);
    }

    /* ==================== 初始化与对外接口 ==================== */

    function init() {
        bindEvents();
        applyLangUi();
        refreshState();
        connectEvents();
    }

    global.GM = {
        S: G,
        byId: byId,
        esc: esc,
        eqi: eqi,
        t: t,
        errMsg: errMsg,
        fetchJSON: fetchJSON,
        toast: toast,
        loadingHtml: loadingHtml,
        setInlineState: setInlineState,
        hideInlineState: hideInlineState,
        cefQuery: cefQuery,
        sourceLabel: sourceLabel,
        srcTagHtml: srcTagHtml,
        rowHtml: rowHtml,
        availSet: availSet,
        availState: availState,
        availLabel: availLabel,
        availMark: availMark,
        availTagHtml: availTagHtml,
        findProfile: findProfile,
        defaultBiosLabel: defaultBiosLabel,
        splitCsv: splitCsv,
        biosItemsChips: biosItemsChips,
        effectiveBiosHtml: effectiveBiosHtml,
        coreShortName: coreShortName,
        coreDisplayName: coreDisplayName,
        effectiveCoreText: effectiveCoreText,
        findPlatform: findPlatform,
        systemSelectHtml: systemSelectHtml,
        platformSourceBadge: platformSourceBadge,
        platformStatusBadge: platformStatusBadge,
        applyConfig: applyConfig,
        applyLaunch: applyLaunch,
        loadCatalog: loadCatalog,
        loadPlatforms: loadPlatforms,
        refreshState: refreshState,
        onProfileChanged: onProfileChanged,
        switchView: setView,
        stopGame: stopGame,
        selectedVersionFormat: selectedVersionFormat
    };

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})(window);
