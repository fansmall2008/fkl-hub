/**
 * bigscreen.js — 大屏模式 v2 主控（window.BS）
 *
 * 职责：
 *   - 全局状态与数据拉取（/api/*）、SSE 订阅（state / config / launch / local / profile）
 *   - hash 路由：#/platforms #/games #/steam #/local #/settings
 *   - 覆盖层栈与焦点层锁定（与 bigscreen-nav.js 协作）
 *   - 平台 / 游戏网格 / 详情 / Steam / 本地游戏 视图渲染
 *   - 启动覆盖层（FK 游戏、本地游戏）、退出确认、Splash、JCEF 桥
 *   - 设置视图委托给 settings.js（window.BSSettings）
 *
 * 本文件不执行任何来自远程/主题的脚本；所有动态文本均经 esc() 转义。
 */
(function (global) {
    'use strict';

    var GAMES_PAGE_SIZE = 48;
    var VIEWS = ['platforms', 'games', 'steam', 'local', 'settings'];
    var VIEW_IDS = {
        platforms: 'bsPlatformsView',
        games: 'bsGamesView',
        steam: 'bsSteamView',
        local: 'bsLocalView',
        settings: 'bsSettingsView'
    };
    var OVERLAY_IDS = {
        splash: 'bsSplash',
        launch: 'bsLaunchOverlay',
        config: 'bsConfigOverlay',
        localEditor: 'bsLocalEditor',
        exitConfirm: 'bsExitConfirm',
        confirm: 'bsConfirmOverlay'
    };

    var I18n = global.I18n;
    var Nav = global.BSNav;
    var Theme = global.BSTheme;
    var Sounds = global.SoundEngine;

    var state = {
        version: '',
        view: '',
        fk: {},
        config: {},
        retroArch: {},
        launchStatus: null,

        platforms: [],
        platformsLoaded: false,
        platformsLoading: false,
        platformsError: null,
        platformsConnected: true,
        platformsMessage: '',
        currentPlatformId: readStoredPlatformId(),

        games: {
            platformId: null,
            loadedForPlatformId: null,
            items: [],
            page: 1,
            pageSize: GAMES_PAGE_SIZE,
            total: 0,
            totalPages: 1,
            loading: false,
            error: null,
            seq: 0
        },

        detailGame: null,
        detailError: null,
        detailSeq: 0,
        detailVideoFailed: null,

        gamepad: { connected: false, id: null, mapping: null },

        steam: { loading: false, loaded: false, data: null, error: null, seq: 0 },
        local: { loading: false, loaded: false, games: [], error: null, seq: 0 },

        settingsTab: 'theme'
    };

    var overlayStack = [];
    var activeLayerEl = null;
    var platformsPromise = null;
    var detailTimer = null;
    var toastTimer = null;
    var eventSource = null;
    var launchUi = { name: '', tracking: false, pollTimer: null, lastErrorShown: null };
    var pendingDelete = null;
    var localSaving = false;

    /* ==================== 基础工具 ==================== */

    function byId(id) {
        return document.getElementById(id);
    }

    function esc(v) {
        return String(v == null ? '' : v)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    function t(key, vars) {
        if (I18n && typeof I18n.t === 'function') return I18n.t(key, vars);
        return key;
    }

    function sound(name) {
        try {
            if (Sounds && typeof Sounds.play === 'function') Sounds.play(name);
        } catch (e) { /* ignore */ }
    }

    function errMsg(e) {
        if (!e) return '';
        if (typeof e === 'string') return e;
        return e.message ? String(e.message) : String(e);
    }

    function readStoredPlatformId() {
        try {
            if (global.localStorage) return global.localStorage.getItem('bs.currentPlatformId') || '';
        } catch (e) { /* ignore */ }
        return '';
    }

    function storePlatformId(id) {
        try {
            if (!global.localStorage) return;
            if (id) global.localStorage.setItem('bs.currentPlatformId', String(id));
            else global.localStorage.removeItem('bs.currentPlatformId');
        } catch (e) { /* ignore */ }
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

    function showToast(msg, kind, ms) {
        var el = byId('bsToast');
        if (!el) return;
        el.textContent = msg || '';
        el.className = 'bs-toast' + (kind ? ' bs-toast-' + kind : '');
        if (toastTimer) global.clearTimeout(toastTimer);
        toastTimer = global.setTimeout(function () {
            toastTimer = null;
            var node = byId('bsToast');
            if (node) node.classList.add('hidden');
        }, (typeof ms === 'number' && ms > 0) ? ms : 2600);
    }

    /* ==================== 覆盖层栈与焦点层锁定 ==================== */

    function installLayerFilter() {
        if (!Nav || Nav._layerFilterInstalled) return;
        var base = Nav.focusables;
        Nav.focusables = function () {
            var list = base.call(this);
            if (!activeLayerEl) return list;
            return list.filter(function (el) { return activeLayerEl.contains(el); });
        };
        Nav._layerFilterInstalled = true;
    }

    function overlayEl(name) {
        var id = OVERLAY_IDS[name];
        return id ? byId(id) : null;
    }

    function stackHas(name) {
        for (var i = 0; i < overlayStack.length; i++) {
            if (overlayStack[i].name === name) return true;
        }
        return false;
    }

    function hasOverlay() {
        return overlayStack.length > 0;
    }

    function isFocusableNow(el) {
        if (!el || !el.getAttribute || el.getAttribute('data-focusable') == null) return false;
        if (el.disabled) return false;
        if (!document.documentElement.contains(el)) return false;
        var style = global.getComputedStyle(el);
        if (!style || style.display === 'none' || style.visibility === 'hidden') return false;
        var r = el.getBoundingClientRect();
        return r.width > 0 && r.height > 0;
    }

    function activateLayer(scopeEl, wantFocus) {
        activeLayerEl = scopeEl || null;
        if (Nav.current && (!activeLayerEl || !activeLayerEl.contains(Nav.current) || !isFocusableNow(Nav.current))) {
            try { Nav.current.classList.remove('bs-focused'); } catch (e) { /* ignore */ }
            Nav.current = null;
        }
        var items = Nav.focusables();
        if (!items.length) {
            Nav.current = null;
            return;
        }
        if (wantFocus && items.indexOf(wantFocus) >= 0) {
            Nav.focus(wantFocus, { force: true, smooth: false });
        } else if (Nav.current && items.indexOf(Nav.current) >= 0) {
            Nav.current.classList.add('bs-focused');
        } else {
            Nav.focus(items[0], { force: true, smooth: false });
        }
    }

    function preferElement(preferSel) {
        if (!preferSel) return null;
        if (typeof preferSel === 'string') {
            try { return document.querySelector(preferSel); } catch (e) { return null; }
        }
        return (preferSel.nodeType === 1) ? preferSel : null;
    }

    function openOverlay(name, preferSel) {
        var el = overlayEl(name);
        if (!el) return;
        var want = preferElement(preferSel);
        for (var i = 0; i < overlayStack.length; i++) {
            if (overlayStack[i].name === name) {
                activateLayer(el, want);
                return;
            }
        }
        var ret = Nav.current;
        el.classList.remove('hidden');
        overlayStack.push({ name: name, el: el, returnFocus: ret });
        activateLayer(el, want);
    }

    function closeOverlay(name) {
        var idx = -1;
        for (var i = overlayStack.length - 1; i >= 0; i--) {
            if (overlayStack[i].name === name) { idx = i; break; }
        }
        if (idx < 0) return;
        var entry = overlayStack[idx];
        for (var j = overlayStack.length - 1; j >= idx; j--) {
            if (overlayStack[j].el) overlayStack[j].el.classList.add('hidden');
        }
        overlayStack.length = idx;
        var top = overlayStack.length ? overlayStack[overlayStack.length - 1] : null;
        var scope = top ? top.el : null;
        var want = entry.returnFocus;
        if (!want || !isFocusableNow(want)) want = null;
        activateLayer(scope, want);
    }

    function closeConfigOverlay() {
        if (global.BSSettings && typeof global.BSSettings.closeGameConfig === 'function') {
            global.BSSettings.closeGameConfig();
        }
        closeOverlay('config');
    }

    /* ==================== 路由与焦点辅助 ==================== */

    function viewFromHash() {
        var h = String(global.location.hash || '');
        var m = /^#\/([a-z]+)/.exec(h);
        if (m && VIEWS.indexOf(m[1]) >= 0) return m[1];
        return '';
    }

    function navigate(view) {
        if (VIEWS.indexOf(view) < 0) view = 'platforms';
        var target = '#/' + view;
        if (global.location.hash === target) {
            applyView(view);
        } else {
            try {
                global.location.hash = target;
            } catch (e) {
                applyView(view);
            }
        }
    }

    function routeFromHash() {
        var v = viewFromHash() || 'platforms';
        applyView(v);
    }

    function showView(view) {
        Object.keys(VIEW_IDS).forEach(function (k) {
            var el = byId(VIEW_IDS[k]);
            if (el) el.classList.toggle('hidden', k !== view);
        });
    }

    function renderNavActive(view) {
        var navKey = (view === 'games') ? 'platforms' : view;
        var btns = document.querySelectorAll('#bsTopbar .bs-nav-btn[data-nav]');
        for (var i = 0; i < btns.length; i++) {
            var b = btns[i];
            if (b.getAttribute('data-nav') === navKey) b.classList.add('bs-nav-active');
            else b.classList.remove('bs-nav-active');
        }
    }

    function refreshFocus(selectors) {
        if (hasOverlay() || !Nav) return;
        var list = Array.isArray(selectors) ? selectors : (selectors ? [selectors] : []);
        var items = Nav.focusables();
        for (var i = 0; i < list.length; i++) {
            var el = null;
            try { el = document.querySelector(list[i]); } catch (e) { el = null; }
            if (el && items.indexOf(el) >= 0) {
                Nav.refresh({ prefer: list[i] });
                return;
            }
        }
        Nav.refresh();
    }

    function focusElement(el) {
        if (!el || hasOverlay() || !Nav) return false;
        var items = Nav.focusables();
        if (items.indexOf(el) < 0) return false;
        Nav.focus(el, { force: true, smooth: false });
        return true;
    }

    function applyView(view) {
        if (VIEWS.indexOf(view) < 0) view = 'platforms';
        if (view === 'games') {
            var pid = state.currentPlatformId;
            if (!pid) { navigate('platforms'); return; }
            if (!state.platformsLoaded) {
                state.view = 'games';
                showView('games');
                renderNavActive('games');
                renderGames();
                loadPlatforms().then(function () {
                    if (state.view === 'games') applyView('games');
                });
                return;
            }
            var platform = findPlatformById(pid);
            if (!platformAvailable(platform)) {
                state.currentPlatformId = '';
                storePlatformId('');
                navigate('platforms');
                return;
            }
        }
        var prevView = state.view;
        state.view = view;
        if (prevView === 'games' && view !== 'games') {
            pauseDetailVideo();
            if (detailTimer) { global.clearTimeout(detailTimer); detailTimer = null; }
        }
        showView(view);
        renderNavActive(view);
        if (view === 'platforms') {
            if (!state.platformsLoaded && !state.platformsLoading) loadPlatforms();
            renderPlatforms();
            refreshFocus(['#bsPlatformRail .bs-platform-card', '#bsPlatformsView [data-focusable]']);
        } else if (view === 'games') {
            var g = state.games;
            var pid2 = state.currentPlatformId;
            if (String(g.loadedForPlatformId) !== String(pid2) && !(g.loading && String(g.platformId) === String(pid2))) {
                loadGames(1);
            } else {
                renderGames();
                refreshFocus(['#bsGameGrid .bs-game-card', '#bsGamesView [data-focusable]']);
            }
        } else if (view === 'steam') {
            renderSteam();
            if (!state.steam.loaded && !state.steam.loading) {
                loadSteam(false);
            } else {
                refreshFocus(['#bsSteamGrid .bs-game-card', '#bsSteamView [data-focusable]']);
            }
        } else if (view === 'local') {
            renderLocal();
            if (!state.local.loaded && !state.local.loading) {
                loadLocal(false);
            } else {
                refreshFocus(['#bsLocalGrid .bs-game-card', '#bsLocalView [data-focusable]']);
            }
        } else if (view === 'settings') {
            renderSettings();
            refreshFocus(['#bsSettingsTabs .bs-tab.bs-tab-active']);
        }
    }

    /* ==================== 平台视图 ==================== */

    function findPlatformById(id) {
        if (id == null || id === '') return null;
        var list = state.platforms || [];
        for (var i = 0; i < list.length; i++) {
            if (list[i] && String(list[i].id) === String(id)) return list[i];
        }
        return null;
    }

    function platformAvailable(p) {
        return !!(p && p.playable === true && p.enabled !== false);
    }

    function visiblePlatforms() {
        var out = [];
        var list = state.platforms || [];
        for (var i = 0; i < list.length; i++) {
            if (platformAvailable(list[i])) out.push(list[i]);
        }
        return out;
    }

    function loadPlatforms(force) {
        if (state.platformsLoading && platformsPromise) return platformsPromise;
        if (state.platformsLoaded && !force) return Promise.resolve();
        state.platformsLoading = true;
        state.platformsError = null;
        renderPlatforms();
        if (state.view === 'platforms') refreshFocus(['#bsPlatformsView [data-focusable]']);
        platformsPromise = fetchJSON('/api/platforms').then(function (data) {
            state.platformsLoading = false;
            state.platformsLoaded = true;
            state.platformsConnected = !data || data.connected !== false;
            state.platformsMessage = (data && data.message) ? String(data.message) : '';
            state.platforms = (data && Array.isArray(data.platforms)) ? data.platforms : [];
            renderPlatforms();
            if (state.view === 'platforms') {
                refreshFocus(['#bsPlatformRail .bs-platform-card', '#bsPlatformsView [data-focusable]']);
            }
        }).catch(function (e) {
            state.platformsLoading = false;
            state.platformsLoaded = true;
            state.platformsError = errMsg(e);
            state.platforms = [];
            state.platformsConnected = false;
            renderPlatforms();
            if (state.view === 'platforms') refreshFocus(['#bsPlatformsView [data-focusable]']);
        }).then(function () {
            platformsPromise = null;
        });
        return platformsPromise;
    }

    function platformCardHtml(p) {
        if (!p) return '';
        var icon = p.iconUrl
            ? '<img class="bs-platform-icon" src="' + esc(p.iconUrl) + '" alt="" loading="lazy" onerror="BS.onPlatformIconError(this)">'
            : '<span class="bs-platform-emoji">🎮</span>';
        var count = (p.gameCount != null && p.gameCount !== '')
            ? '<span class="bs-platform-count">' + esc(String(p.gameCount)) + ' ' + esc(t('bs_games_unit')) + '</span>'
            : '';
        var selected = String(p.id) === String(state.currentPlatformId) ? ' bs-platform-selected' : '';
        return '<button type="button" class="bs-platform-card' + selected + '" data-focusable data-action="select-platform" data-platform-id="' + esc(p.id) + '">' +
            icon +
            '<span class="bs-platform-name">' + esc(p.name || ('#' + p.id)) + '</span>' +
            count +
            '</button>';
    }

    function renderPlatforms() {
        var loadingEl = byId('bsPlatformsLoading');
        var rail = byId('bsPlatformRail');
        var empty = byId('bsPlatformsEmpty');
        var emptyText = byId('bsPlatformsEmptyText');
        var loading = !!state.platformsLoading;
        var visible = visiblePlatforms();
        if (loadingEl) loadingEl.classList.toggle('hidden', !(loading && state.platforms.length === 0));
        if (rail) {
            if (visible.length) {
                var html = '';
                for (var i = 0; i < visible.length; i++) html += platformCardHtml(visible[i]);
                rail.innerHTML = html;
            } else {
                rail.innerHTML = '';
            }
        }
        var showEmpty = !loading && visible.length === 0;
        var text = '';
        if (showEmpty) {
            if (state.platformsError) {
                text = t('bs_load_failed') + ': ' + state.platformsError;
            } else if (state.platformsConnected === false) {
                text = t('bs_fk_disconnected') + ' · ' +
                    (state.platformsMessage || t('bs_fk_disconnected_hint'));
            } else {
                text = t('bs_no_platforms_hint');
            }
        }
        if (empty) empty.classList.toggle('hidden', !showEmpty);
        if (emptyText) emptyText.textContent = text;
    }

    function onPlatformIconError(img) {
        if (!img) return;
        try { img.style.display = 'none'; } catch (e) { /* ignore */ }
        var host = null;
        if (img.closest) host = img.closest('.bs-platform-card') || img.closest('.bs-platform-row-icon');
        if (!host) host = img.parentNode;
        if (!host) return;
        if (host.querySelector && host.querySelector('.bs-platform-emoji')) return;
        var emoji = document.createElement('span');
        emoji.className = 'bs-platform-emoji';
        emoji.textContent = '🎮';
        if (img.nextSibling) host.insertBefore(emoji, img.nextSibling);
        else host.appendChild(emoji);
    }

    function selectPlatform(id) {
        var p = findPlatformById(id);
        if (!platformAvailable(p)) return;
        state.currentPlatformId = String(id);
        storePlatformId(state.currentPlatformId);
        renderPlatforms();
        sound('click');
        navigate('games');
    }

    /* ==================== 游戏列表视图 ==================== */

    function findSummaryById(id) {
        if (id == null) return null;
        var items = state.games.items || [];
        for (var i = 0; i < items.length; i++) {
            if (items[i] && String(items[i].id) === String(id)) return items[i];
        }
        if (state.detailGame && String(state.detailGame.id) === String(id)) return state.detailGame;
        return null;
    }

    function resetDetail() {
        state.detailGame = null;
        state.detailError = null;
        state.detailSeq++;
        state.detailVideoFailed = null;
        if (detailTimer) { global.clearTimeout(detailTimer); detailTimer = null; }
        renderDetail();
    }

    function loadGames(page) {
        var pid = state.currentPlatformId;
        if (!pid) { navigate('platforms'); return; }
        var g = state.games;
        var pnum = Math.max(1, Number(page) || 1);
        var seq = ++g.seq;
        g.loading = true;
        g.error = null;
        g.platformId = String(pid);
        g.page = pnum;
        if (String(g.loadedForPlatformId) !== String(pid)) {
            g.items = [];
            g.total = 0;
            g.totalPages = 1;
            resetDetail();
        }
        renderGames();
        if (state.view === 'games') refreshFocus(['#bsGamesView .bs-back-btn', '#bsGamesView [data-focusable]']);
        fetchJSON('/api/games?platformId=' + encodeURIComponent(pid) + '&page=' + pnum + '&pageSize=' + g.pageSize)
            .then(function (data) {
                if (seq !== g.seq) return;
                if (String(state.currentPlatformId) !== String(pid)) return;
                g.loading = false;
                g.error = null;
                g.platformId = String(pid);
                g.loadedForPlatformId = String(pid);
                g.items = (data && Array.isArray(data.games)) ? data.games : [];
                g.page = (data && data.page != null) ? data.page : pnum;
                g.total = (data && data.total != null) ? data.total : g.items.length;
                g.totalPages = Math.max(1, (data && data.totalPages != null) ? data.totalPages : 1);
                if (data && data.pageSize != null) g.pageSize = data.pageSize;
                resetDetail();
                var grid = byId('bsGameGrid');
                if (grid) grid.scrollTop = 0;
                if (state.view === 'games') {
                    renderGames();
                    if (!focusElement(document.querySelector('#bsGameGrid .bs-game-card'))) {
                        refreshFocus(['#bsGamesView [data-focusable]']);
                    }
                }
            }).catch(function (e) {
                if (seq !== g.seq) return;
                g.loading = false;
                g.error = errMsg(e);
                g.items = [];
                resetDetail();
                if (state.view === 'games') {
                    renderGames();
                    refreshFocus(['#bsGamesView [data-focusable]']);
                }
            });
    }

    function gameCardHtml(g) {
        if (!g) return '';
        var name = g.name || '';
        var cover = g.coverUrl
            ? '<img class="bs-cover-img" src="' + esc(g.coverUrl) + '" alt="" loading="lazy" onerror="BS.onCoverError(this)">'
            : '';
        var missing = (g.exists === false)
            ? '<span class="bs-badge">' + esc(t('bs_missing_file')) + '</span>'
            : '';
        return '<article class="bs-game-card" data-focusable data-action="play" data-game-id="' + esc(g.id) + '">' +
            '<div class="bs-cover"><div class="bs-cover-fallback">🎮</div>' + cover + missing + '</div>' +
            '<div class="bs-game-title">' + esc(name) + '</div>' +
            '</article>';
    }

    function renderGames() {
        var g = state.games;
        var platform = findPlatformById(state.currentPlatformId);
        var title = byId('bsGamesTitle');
        if (title) title.textContent = platform ? (platform.name || ('#' + platform.id)) : t('bs_library');
        var subtitle = byId('bsGamesSubtitle');
        if (subtitle) {
            if (g.loading) subtitle.textContent = t('bs_loading');
            else if (g.error) subtitle.textContent = t('bs_load_failed');
            else if (String(g.loadedForPlatformId) === String(state.currentPlatformId)) {
                subtitle.textContent = (g.total || 0) + ' ' + t('bs_games_unit');
            } else {
                subtitle.textContent = '';
            }
        }
        var grid = byId('bsGameGrid');
        var stateEl = byId('bsGamesState');
        var pager = byId('bsGamesPager');
        var pagerInfo = byId('bsGamesPagerInfo');
        var prevBtn = pager ? pager.querySelector('[data-action="page"][data-page="prev"]') : null;
        var nextBtn = pager ? pager.querySelector('[data-action="page"][data-page="next"]') : null;
        var items = g.items || [];
        var showList = !g.loading && !g.error && items.length > 0;
        if (grid) {
            if (showList) {
                var html = '';
                for (var i = 0; i < items.length; i++) html += gameCardHtml(items[i]);
                grid.innerHTML = html;
                grid.classList.remove('hidden');
            } else {
                grid.innerHTML = '';
                grid.classList.add('hidden');
            }
        }
        if (stateEl) {
            if (!showList) {
                stateEl.classList.remove('hidden');
                if (g.error) {
                    stateEl.innerHTML = '<div class="bs-error">' + esc(t('bs_load_failed') + ': ' + g.error) + '</div>';
                } else if (g.loading) {
                    stateEl.innerHTML = '<div class="bs-loading">' + esc(t('bs_loading')) + '</div>';
                } else {
                    stateEl.innerHTML = '<div>' + esc(t('bs_no_games')) + '</div>';
                }
            } else {
                stateEl.innerHTML = '';
                stateEl.classList.add('hidden');
            }
        }
        var totalPages = Math.max(1, g.totalPages || 1);
        if (pagerInfo) pagerInfo.textContent = t('bs_page_info', { page: g.page || 1, total: totalPages });
        if (prevBtn) prevBtn.disabled = !!g.loading || (g.page || 1) <= 1;
        if (nextBtn) nextBtn.disabled = !!g.loading || (g.page || 1) >= totalPages;
        if (pager) pager.classList.toggle('hidden', !!g.loading || !showList);
    }

    function onCoverError(img) {
        if (img) {
            try { img.style.display = 'none'; } catch (e) { /* ignore */ }
        }
    }

    /* ==================== 详情面板 ==================== */

    function scheduleDetail(gameId) {
        if (detailTimer) global.clearTimeout(detailTimer);
        detailTimer = global.setTimeout(function () {
            detailTimer = null;
            loadDetail(gameId);
        }, 160);
    }

    function loadDetail(id) {
        id = String(id);
        if (!id) return;
        if (state.detailGame && String(state.detailGame.id) === id) {
            renderDetail();
            return;
        }
        if (state.detailGame) state.detailGame = null;
        state.detailError = null;
        state.detailVideoFailed = null;
        var seq = ++state.detailSeq;
        var summary = findSummaryById(id);
        renderDetail(summary);
        fetchJSON('/api/games/' + encodeURIComponent(id)).then(function (data) {
            if (seq !== state.detailSeq) return;
            if (state.view !== 'games') return;
            var g = data && data.game;
            if (!g) {
                state.detailError = t('bs_load_failed');
                renderDetail(summary);
                return;
            }
            state.detailGame = g;
            state.detailError = null;
            renderDetail();
        }).catch(function (e) {
            if (seq !== state.detailSeq) return;
            if (state.view !== 'games') return;
            state.detailGame = null;
            state.detailError = errMsg(e);
            renderDetail(summary);
        });
    }

    function detailMetaRow(key, value) {
        if (value == null) return '';
        var v = String(value).trim();
        if (!v) return '';
        return '<div class="bs-detail-row"><span class="bs-detail-key">' + esc(key) + '</span>' +
            '<span class="bs-detail-val">' + esc(v) + '</span></div>';
    }

    function detailMediaHtml(g, prefs) {
        var media = (g && g.media) || {};
        var mode = (prefs && prefs.media) ? prefs.media : 'auto';
        if (mode === 'none') return '';
        var skipVideo = state.detailVideoFailed != null && String(state.detailVideoFailed) === String(g.id);
        function pick(keys) {
            for (var i = 0; i < keys.length; i++) {
                var k = keys[i];
                if (media[k]) return { key: k, url: media[k], video: /^video/i.test(k) };
            }
            return null;
        }
        var videoKeys = ['video', 'videoNormalized'];
        var shotKeys = ['fanart', 'ss', 'sstitle', 'steamgrid', 'image', 'thumbnail', 'box2d', 'box2dBack', 'box3D'];
        var imageKeys = ['box2d', 'box3D', 'steamgrid', 'image', 'thumbnail', 'box2dBack', 'box2dSide', 'ss', 'fanart'];
        var wheelKeys = ['wheelHd', 'wheel', 'wheelCarbon', 'wheelSteel'];
        var marqueeKeys = ['marquee', 'screenmarquee', 'screenmarqueesmall'];
        var chosen = null;
        var contain = false;
        if (mode === 'video') {
            if (!skipVideo) chosen = pick(videoKeys);
        } else if (mode === 'image') {
            chosen = pick(imageKeys);
        } else if (mode === 'wheel') {
            chosen = pick(wheelKeys);
            contain = true;
        } else if (mode === 'marquee') {
            chosen = pick(marqueeKeys);
            contain = true;
        } else {
            if (!skipVideo) chosen = pick(videoKeys);
            if (!chosen) chosen = pick(shotKeys);
            if (!chosen) { chosen = pick(wheelKeys); contain = true; }
            if (!chosen) { chosen = pick(marqueeKeys); contain = true; }
        }
        if (!chosen) return '';
        if (chosen.video) {
            var attrs = 'class="bs-detail-media" src="' + esc(chosen.url) + '" onerror="BS.onDetailMediaError(this)"';
            if (prefs && prefs.videoAutoplay) {
                attrs += ' autoplay loop playsinline';
                if (prefs.videoMuted) attrs += ' muted';
                attrs += ' preload="auto"';
            } else {
                attrs += ' controls preload="metadata"';
            }
            return '<video ' + attrs + '></video>';
        }
        return '<img class="bs-detail-media' + (contain ? ' is-contain' : '') + '" src="' + esc(chosen.url) +
            '" alt="" onerror="BS.onDetailMediaError(this)">';
    }

    function renderDetail(fallback) {
        var el = byId('bsDetail');
        if (!el) return;
        var layout = (Theme && Theme.layout) ? Theme.layout() : {};
        if (layout && layout.detail && layout.detail.visible === false) {
            el.classList.add('hidden');
            el.innerHTML = '';
            return;
        }
        var g = state.detailGame || fallback || null;
        if (!g) {
            if (state.detailError) {
                el.classList.remove('hidden');
                el.innerHTML = '<div class="bs-detail-body"><div class="bs-error">' +
                    esc(state.detailError) + '</div></div>';
            } else {
                el.classList.add('hidden');
                el.innerHTML = '';
            }
            return;
        }
        var prefs = (Theme && Theme.mediaPrefs) ? Theme.mediaPrefs()
            : { media: 'auto', videoAutoplay: true, videoMuted: true, descLines: 6 };
        var mediaHtml = state.detailError ? '' : detailMediaHtml(g, prefs);
        var title = g.translatedName || g.name || '';
        var orig = (g.translatedName && g.name && g.translatedName !== g.name) ? g.name : '';
        var desc = g.translatedDesc || g.desc || '';
        var html = '<div class="bs-detail-media-wrap">' +
            (mediaHtml || '<div class="bs-detail-noimg">🎮</div>') + '</div>';
        html += '<div class="bs-detail-body">';
        html += '<h2 class="bs-detail-name">' + esc(title) + '</h2>';
        if (orig) html += '<div class="bs-detail-orig">' + esc(orig) + '</div>';
        if (desc) html += '<div class="bs-detail-desc">' + esc(desc) + '</div>';
        if (state.detailError) html += '<div class="bs-error">' + esc(state.detailError) + '</div>';
        var meta = '';
        meta += detailMetaRow(t('bs_genre'), g.genre);
        meta += detailMetaRow(t('bs_release'), g.releaseDate);
        meta += detailMetaRow(t('bs_players'), g.players);
        meta += detailMetaRow(t('bs_developer'), g.developer);
        meta += detailMetaRow(t('bs_publisher'), g.publisher);
        meta += detailMetaRow(t('bs_rating'), g.rating);
        if (meta) html += '<div class="bs-detail-meta">' + meta + '</div>';
        if (g.id != null) {
            html += '<div class="bs-detail-actions">' +
                '<button type="button" class="bs-btn bs-btn-primary" data-focusable data-action="play-detail" data-game-id="' +
                esc(g.id) + '">' + esc(t('bs_play')) + '</button>' +
                '<button type="button" class="bs-btn" data-focusable data-action="game-config" data-game-id="' +
                esc(g.id) + '">' + esc(t('bs_game_config')) + '</button>' +
                '</div>';
        }
        html += '</div>';
        el.innerHTML = html;
        el.classList.remove('hidden');
        var vid = el.querySelector('video');
        if (vid && prefs && prefs.videoAutoplay) {
            try {
                vid.muted = prefs.videoMuted !== false;
                var pr = vid.play();
                if (pr && typeof pr.catch === 'function') pr.catch(function () { /* autoplay blocked */ });
            } catch (e) { /* ignore */ }
        }
    }

    function pauseDetailVideo() {
        var vids = document.querySelectorAll('#bsDetail video');
        for (var i = 0; i < vids.length; i++) {
            try { vids[i].pause(); } catch (e) { /* ignore */ }
        }
    }

    function onDetailMediaError(el) {
        if (!el) return;
        var tag = (el.tagName || '').toUpperCase();
        if (tag === 'VIDEO') {
            if (state.detailGame) {
                state.detailVideoFailed = state.detailGame.id;
                renderDetail();
            }
            return;
        }
        var wrap = el.parentNode;
        if (wrap) {
            try { wrap.removeChild(el); } catch (e) { /* ignore */ }
            if (wrap.classList && wrap.classList.contains('bs-detail-media-wrap') && !wrap.querySelector('.bs-detail-noimg')) {
                var d = document.createElement('div');
                d.className = 'bs-detail-noimg';
                d.textContent = '🎮';
                wrap.appendChild(d);
            }
        }
    }

    /* ==================== Steam 视图 ==================== */

    function steamCardHtml(g) {
        if (!g) return '';
        var name = g.name || ('App ' + (g.appId != null ? g.appId : ''));
        var cover = g.coverUrl
            ? '<img class="bs-cover-img" src="' + esc(g.coverUrl) + '" alt="" loading="lazy" onerror="BS.onCoverError(this)">'
            : '';
        return '<article class="bs-game-card" data-focusable data-action="steam-play" data-app-id="' + esc(g.appId) + '" data-name="' + esc(name) + '">' +
            '<div class="bs-cover"><div class="bs-cover-fallback">🎮</div>' + cover + '</div>' +
            '<div class="bs-game-title">' + esc(name) + '</div>' +
            '</article>';
    }

    function loadSteam(refresh) {
        var s = state.steam;
        if (s.loading && !refresh) return;
        s.loading = true;
        s.error = null;
        if (refresh) s.loaded = false;
        var seq = ++s.seq;
        renderSteam();
        if (state.view === 'steam') refreshFocus(['#bsSteamView [data-focusable]']);
        fetchJSON('/api/steam/games' + (refresh ? '?refresh=1' : '')).then(function (data) {
            if (seq !== s.seq) return;
            s.loading = false;
            s.loaded = true;
            s.error = null;
            s.data = data || { available: false, games: [], note: '' };
            if (state.view === 'steam') {
                renderSteam();
                refreshFocus(['#bsSteamGrid .bs-game-card', '#bsSteamView [data-focusable]']);
            }
        }).catch(function (e) {
            if (seq !== s.seq) return;
            s.loading = false;
            s.error = errMsg(e);
            s.data = null;
            if (state.view === 'steam') {
                renderSteam();
                refreshFocus(['#bsSteamView [data-focusable]']);
            }
            showToast(t('bs_load_failed') + ': ' + errMsg(e), 'error');
        });
    }

    function renderSteam() {
        var s = state.steam;
        var data = s.data || {};
        var games = Array.isArray(data.games) ? data.games : [];
        var sub = byId('bsSteamSubtitle');
        if (sub) {
            sub.removeAttribute('data-i18n');
            if (s.loading) sub.textContent = t('bs_loading');
            else if (s.error) sub.textContent = t('bs_load_failed');
            else if (s.loaded) {
                sub.textContent = t('bs_steam_subtitle') +
                    (games.length ? ' · ' + games.length + ' ' + t('bs_games_unit') : '');
            } else {
                sub.textContent = t('bs_steam_subtitle');
            }
        }
        var grid = byId('bsSteamGrid');
        var empty = byId('bsSteamEmpty');
        var note = byId('bsSteamNote');
        var showList = !s.error && data.available === true && games.length > 0;
        if (grid) {
            if (showList) {
                var html = '';
                for (var i = 0; i < games.length; i++) html += steamCardHtml(games[i]);
                grid.innerHTML = html;
                grid.classList.remove('hidden');
            } else {
                grid.innerHTML = '';
                grid.classList.add('hidden');
            }
        }
        var showEmpty = !showList;
        var noteText = '';
        if (showEmpty) {
            if (s.loading) noteText = t('bs_loading');
            else if (s.error) noteText = t('bs_load_failed') + ': ' + s.error;
            else if (data.available !== true) noteText = data.note || t('bs_steam_unavailable');
            else noteText = data.note || t('bs_steam_empty');
        }
        if (empty) empty.classList.toggle('hidden', !showEmpty);
        if (note) note.textContent = noteText;
    }

    function onSteamPlay(el) {
        var appId = el ? String(el.getAttribute('data-app-id') || '') : '';
        var name = el ? String(el.getAttribute('data-name') || '') : '';
        if (!/^\d+$/.test(appId)) return;
        fetchJSON('/api/launch-local', { method: 'POST', body: { source: 'steam', id: appId } }).then(function () {
            sound('launch');
            showToast(t('bs_toast_steam_sent', { name: name || appId }), 'success');
        }).catch(function (e) {
            sound('error');
            showToast(t('bs_steam_launch_failed') + ': ' + errMsg(e), 'error');
        });
    }

    /* ==================== 本地游戏视图 ==================== */

    function localCardHtml(g) {
        if (!g) return '';
        var name = g.name || '';
        var cover = g.coverUrl
            ? '<img class="bs-cover-img" src="' + esc(g.coverUrl) + '" alt="" loading="lazy" onerror="BS.onCoverError(this)">'
            : '';
        return '<article class="bs-game-card" data-focusable data-action="local-play" data-local-id="' + esc(g.id) + '" data-name="' + esc(name) + '">' +
            '<div class="bs-cover"><div class="bs-cover-fallback">🎮</div>' + cover + '</div>' +
            '<div class="bs-game-title">' + esc(name) + '</div>' +
            '<div class="bs-card-actions">' +
            '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="local-edit" data-local-id="' + esc(g.id) + '">' +
            esc(t('bs_local_edit_action')) + '</button>' +
            '<button type="button" class="bs-btn bs-btn-small bs-btn-danger" data-focusable data-action="local-delete" data-local-id="' + esc(g.id) + '" data-name="' + esc(name) + '">' +
            esc(t('bs_local_delete')) + '</button>' +
            '</div>' +
            '</article>';
    }

    function loadLocal(force) {
        var s = state.local;
        if (s.loading && !force) return;
        s.loading = true;
        s.error = null;
        if (force) s.loaded = false;
        var seq = ++s.seq;
        renderLocal();
        if (state.view === 'local') refreshFocus(['#bsLocalView [data-focusable]']);
        fetchJSON('/api/local/games').then(function (data) {
            if (seq !== s.seq) return;
            s.loading = false;
            s.loaded = true;
            s.error = null;
            s.games = (data && Array.isArray(data.games)) ? data.games : [];
            if (state.view === 'local') {
                renderLocal();
                refreshFocus(['#bsLocalGrid .bs-game-card', '#bsLocalView [data-focusable]']);
            }
        }).catch(function (e) {
            if (seq !== s.seq) return;
            s.loading = false;
            s.error = errMsg(e);
            if (state.view === 'local') {
                renderLocal();
                refreshFocus(['#bsLocalView [data-focusable]']);
            }
            showToast(t('bs_load_failed') + ': ' + errMsg(e), 'error');
        });
    }

    function renderLocal() {
        var s = state.local;
        var games = s.games || [];
        var sub = byId('bsLocalSubtitle');
        if (sub) {
            sub.removeAttribute('data-i18n');
            if (s.loading) sub.textContent = t('bs_loading');
            else if (s.error) sub.textContent = t('bs_load_failed');
            else if (s.loaded && games.length) {
                sub.textContent = t('bs_local_subtitle') + ' · ' + games.length + ' ' + t('bs_games_unit');
            } else {
                sub.textContent = t('bs_local_subtitle');
            }
        }
        var grid = byId('bsLocalGrid');
        var empty = byId('bsLocalEmpty');
        var emptyText = empty ? empty.querySelector('.bs-empty-text') : null;
        var showList = !s.error && games.length > 0;
        if (grid) {
            if (showList) {
                var html = '';
                for (var i = 0; i < games.length; i++) html += localCardHtml(games[i]);
                grid.innerHTML = html;
                grid.classList.remove('hidden');
            } else {
                grid.innerHTML = '';
                grid.classList.add('hidden');
            }
        }
        var showEmpty = !showList;
        var text = '';
        if (showEmpty) {
            if (s.loading) text = t('bs_loading');
            else if (s.error) text = t('bs_load_failed') + ': ' + s.error;
            else text = t('bs_local_empty');
        }
        if (empty) empty.classList.toggle('hidden', !showEmpty);
        if (emptyText) {
            emptyText.removeAttribute('data-i18n');
            emptyText.textContent = text;
        }
    }

    function upsertLocalGame(game) {
        if (!game || !game.id) return;
        var list = state.local.games || [];
        var found = false;
        for (var i = 0; i < list.length; i++) {
            if (list[i] && String(list[i].id) === String(game.id)) { list[i] = game; found = true; break; }
        }
        if (!found) list.push(game);
        state.local.games = list;
        if (state.view === 'local') renderLocal();
    }

    function removeLocalGame(id) {
        var list = state.local.games || [];
        var out = [];
        for (var i = 0; i < list.length; i++) {
            if (list[i] && String(list[i].id) !== String(id)) out.push(list[i]);
        }
        state.local.games = out;
        if (state.view === 'local') renderLocal();
    }

    function openLocalEditor(game) {
        var title = byId('bsLocalEditorTitle');
        if (title) {
            title.removeAttribute('data-i18n');
            title.textContent = t(game ? 'bs_local_edit' : 'bs_local_add');
        }
        var set = function (id, val) {
            var el = byId(id);
            if (el) el.value = (val == null) ? '' : String(val);
        };
        set('bsLocalId', game ? (game.id || '') : '');
        set('bsLocalName', game ? (game.name || '') : '');
        set('bsLocalCommand', game ? (game.command || '') : '');
        set('bsLocalArgs', game ? (game.args || '') : '');
        set('bsLocalWorkdir', game ? (game.workingDir || '') : '');
        set('bsLocalCover', game ? (game.cover || '') : '');
        set('bsLocalSystem', game ? (game.systemKey || '') : '');
        sound('click');
        openOverlay('localEditor', '#bsLocalName');
        global.setTimeout(function () {
            var input = byId('bsLocalName');
            if (input) {
                try {
                    input.focus();
                    if (typeof input.select === 'function') input.select();
                } catch (e) { /* ignore */ }
            }
        }, 30);
    }

    function onLocalEdit(el) {
        var id = el ? String(el.getAttribute('data-local-id') || '') : '';
        var list = state.local.games || [];
        var game = null;
        for (var i = 0; i < list.length; i++) {
            if (list[i] && String(list[i].id) === id) { game = list[i]; break; }
        }
        if (!game) return;
        openLocalEditor(game);
    }

    function saveLocalGame() {
        if (localSaving) return;
        var val = function (id) {
            var el = byId(id);
            return el ? String(el.value || '').trim() : '';
        };
        var id = val('bsLocalId');
        var name = val('bsLocalName');
        var command = val('bsLocalCommand');
        if (!name || !command) {
            sound('error');
            showToast(t('bs_local_required'), 'warning');
            var missing = !name ? byId('bsLocalName') : byId('bsLocalCommand');
            if (missing) {
                if (!focusElement(missing)) {
                    try { missing.focus(); } catch (e) { /* ignore */ }
                }
            }
            return;
        }
        var body = {
            name: name,
            command: command,
            args: val('bsLocalArgs'),
            workingDir: val('bsLocalWorkdir'),
            systemKey: val('bsLocalSystem'),
            cover: val('bsLocalCover')
        };
        if (id) body.id = id;
        localSaving = true;
        fetchJSON('/api/local/games', { method: 'POST', body: body }).then(function (res) {
            localSaving = false;
            sound('toggle');
            showToast(t('bs_local_saved'), 'success');
            closeOverlay('localEditor');
            if (res && res.game) upsertLocalGame(res.game);
            loadLocal(true);
        }).catch(function (e) {
            localSaving = false;
            sound('error');
            showToast(t('bs_local_save_failed') + ': ' + errMsg(e), 'error');
        });
    }

    function onLocalPlay(el) {
        var id = el ? String(el.getAttribute('data-local-id') || '') : '';
        if (!id) return;
        var name = String(el.getAttribute('data-name') || '');
        if (showExistingLaunch(state.launchStatus)) return;
        launchUi.name = name || id;
        launchUi.tracking = true;
        launchUi.lastErrorShown = null;
        sound('launch');
        if (!stackHas('launch')) openOverlay('launch');
        showLaunchOverlay('bs_launching', launchUi.name, '', { spinner: true, canStop: false, canClose: false });
        startLaunchPolling();
        fetchJSON('/api/launch-local', { method: 'POST', body: { source: 'local', id: id } }).then(function () {
            /* 运行状态由 SSE / 轮询推进 */
        }).catch(function (e) {
            launchUi.tracking = false;
            stopLaunchPolling();
            closeOverlay('launch');
            sound('error');
            showToast(t('bs_local_launch_failed') + ': ' + errMsg(e), 'error');
        });
    }

    /* ==================== 确认覆盖层 ==================== */

    function ensureConfirmOverlay() {
        if (byId('bsConfirmOverlay')) return;
        var stage = byId('bsStage') || document.body;
        var el = document.createElement('div');
        el.id = 'bsConfirmOverlay';
        el.className = 'bs-overlay hidden';
        el.innerHTML = '<div class="bs-overlay-card bs-confirm-card">' +
            '<div id="bsConfirmMessage" class="bs-overlay-title"></div>' +
            '<div class="bs-overlay-actions">' +
            '<button type="button" class="bs-btn" data-focusable data-action="confirm-no" data-i18n="bs_cancel">' + esc(t('bs_cancel')) + '</button>' +
            '<button type="button" class="bs-btn bs-btn-danger" data-focusable data-action="confirm-yes" data-i18n="bs_local_delete">' + esc(t('bs_local_delete')) + '</button>' +
            '</div></div>';
        stage.appendChild(el);
        if (I18n && typeof I18n.apply === 'function') I18n.apply(el);
    }

    function onLocalDelete(el) {
        var id = el ? String(el.getAttribute('data-local-id') || '') : '';
        if (!id) return;
        var name = String(el.getAttribute('data-name') || '');
        if (!name) {
            var list = state.local.games || [];
            for (var i = 0; i < list.length; i++) {
                if (list[i] && String(list[i].id) === id) { name = list[i].name || ''; break; }
            }
        }
        ensureConfirmOverlay();
        pendingDelete = { id: id, name: name };
        var msg = byId('bsConfirmMessage');
        if (msg) msg.textContent = t('bs_local_delete_confirm', { name: name || ('#' + id) });
        sound('click');
        openOverlay('confirm', '#bsConfirmOverlay [data-action="confirm-no"]');
    }

    function onConfirmYes() {
        var target = pendingDelete;
        pendingDelete = null;
        closeOverlay('confirm');
        if (!target || !target.id) return;
        fetchJSON('/api/local/games/' + encodeURIComponent(target.id), { method: 'DELETE' }).then(function () {
            sound('toggle');
            removeLocalGame(target.id);
            loadLocal(true);
        }).catch(function (e) {
            sound('error');
            showToast(t('bs_error_generic') + ': ' + errMsg(e), 'error');
        });
    }

    /* ==================== 启动覆盖层 ==================== */

    function showExistingLaunch(ls) {
        if (!ls) return false;
        if (ls.launching) {
            launchUi.tracking = true;
            if (!stackHas('launch')) openOverlay('launch');
            showLaunchOverlay('bs_launching', launchUi.name, ls.progress || '', { spinner: true, canStop: false, canClose: false });
            startLaunchPolling();
            return true;
        }
        if (ls.running) {
            if (!stackHas('launch')) openOverlay('launch');
            var key = (ls.runningKind === 'local') ? 'bs_launch_local_running' : 'bs_launch_running';
            var nm = ls.gameName || launchUi.name || '';
            showLaunchOverlay(key, nm, '', { spinner: false, canStop: !!ls.canStop, canClose: true });
            return true;
        }
        return false;
    }

    function showLaunchOverlay(titleKey, name, progress, opts) {
        opts = opts || {};
        var overlay = overlayEl('launch');
        var titleEl = byId('bsLaunchTitle');
        if (titleEl) titleEl.textContent = t(titleKey, { name: name || '' });
        var progEl = byId('bsLaunchProgress');
        if (progEl) progEl.textContent = progress || '';
        var spinner = byId('bsLaunchSpinner');
        if (spinner) spinner.classList.toggle('hidden', opts.error ? true : (opts.spinner === false));
        var stopBtn = byId('bsLaunchStopBtn');
        if (stopBtn) stopBtn.classList.toggle('hidden', !opts.canStop);
        var closeBtn = byId('bsLaunchCloseBtn');
        if (closeBtn) closeBtn.classList.toggle('hidden', !opts.canClose);
        if (overlay && overlayStack.length && overlayStack[overlayStack.length - 1].name === 'launch') {
            if (opts.canClose) Nav.refresh({ prefer: '#bsLaunchCloseBtn' });
            else if (opts.canStop) Nav.refresh({ prefer: '#bsLaunchStopBtn' });
            else Nav.refresh();
        }
    }

    function applyLaunch(s) {
        if (!s) return;
        state.launchStatus = s;
        var open = stackHas('launch');
        var tracking = launchUi.tracking;
        if (s.launching && (tracking || open)) {
            launchUi.tracking = true;
            if (!open) openOverlay('launch');
            showLaunchOverlay('bs_launching', launchUi.name, s.progress || '', { spinner: true, canStop: false, canClose: false });
            startLaunchPolling();
            return;
        }
        if (s.lastError && (tracking || open)) {
            var isNew = launchUi.lastErrorShown !== s.lastError;
            launchUi.tracking = false;
            stopLaunchPolling();
            if (!open) openOverlay('launch');
            showLaunchOverlay('bs_launch_failed', '', s.lastError, { error: true, canStop: false, canClose: true });
            if (isNew) {
                launchUi.lastErrorShown = s.lastError;
                sound('error');
            }
            return;
        }
        if (s.running && (tracking || open)) {
            launchUi.tracking = false;
            stopLaunchPolling();
            var nm = s.gameName || launchUi.name || '';
            var key = (s.runningKind === 'local') ? 'bs_launch_local_running' : 'bs_launch_running';
            if (!open) openOverlay('launch');
            showLaunchOverlay(key, nm, '', { spinner: false, canStop: !!s.canStop, canClose: true });
            return;
        }
        if (open) closeOverlay('launch');
        if (tracking || open) {
            launchUi.tracking = false;
            stopLaunchPolling();
            launchUi.name = '';
        }
    }

    function startLaunchPolling() {
        if (launchUi.pollTimer) return;
        launchUi.pollTimer = global.setInterval(function () {
            if (!launchUi.tracking && !stackHas('launch')) {
                stopLaunchPolling();
                return;
            }
            fetchJSON('/api/launch/status').then(function (s) {
                if (!s || typeof s.launching !== 'boolean') return;
                applyLaunch(s);
                if (!s.launching && !s.running) stopLaunchPolling();
            }).catch(function () { /* ignore */ });
        }, 900);
    }

    function stopLaunchPolling() {
        if (launchUi.pollTimer) {
            global.clearInterval(launchUi.pollTimer);
            launchUi.pollTimer = null;
        }
    }

    function launchFkGame(game) {
        if (!game || game.id == null) return;
        if (showExistingLaunch(state.launchStatus)) return;
        var name = game.translatedName || game.name || ('#' + game.id);
        launchUi.name = name;
        launchUi.tracking = true;
        launchUi.lastErrorShown = null;
        sound('launch');
        if (!stackHas('launch')) openOverlay('launch');
        showLaunchOverlay('bs_launching', name, '', { spinner: true, canStop: false, canClose: false });
        startLaunchPolling();
        var rawId = String(game.id);
        var gameId = /^\d+$/.test(rawId) ? Number(rawId) : game.id;
        fetchJSON('/api/launch', { method: 'POST', body: { gameId: gameId } }).then(function () {
            /* 状态由 SSE / 轮询推进 */
        }).catch(function (e) {
            launchUi.tracking = false;
            stopLaunchPolling();
            closeOverlay('launch');
            sound('error');
            showToast(t('bs_launch_failed') + ': ' + errMsg(e), 'error');
        });
    }

    function onPlayClick(el) {
        var id = el ? el.getAttribute('data-game-id') : '';
        var g = findSummaryById(id);
        if (!g) return;
        if (g.exists === false) {
            sound('error');
            showToast(t('bs_missing_file'), 'warning');
            return;
        }
        launchFkGame(g);
    }

    function onPlayDetail(el) {
        var id = el ? el.getAttribute('data-game-id') : '';
        var g = state.detailGame;
        if (g && String(g.id) === String(id)) {
            launchFkGame(g);
            return;
        }
        onPlayClick(el);
    }

    function onPage(dir) {
        var g = state.games;
        if (g.loading) return;
        var cur = g.page || 1;
        var total = Math.max(1, g.totalPages || 1);
        var next = (dir === 'prev') ? (cur - 1) : (cur + 1);
        if (next < 1) next = 1;
        if (next > total) next = total;
        if (next === cur) return;
        sound('click');
        loadGames(next);
    }

    function onLaunchStop() {
        sound('click');
        fetchJSON('/api/launch/stop', { method: 'POST' }).then(function (res) {
            showToast(t('bs_stop_requested'), (res && res.stopped === false) ? 'warning' : 'success');
            if (res && res.stopped === false) {
                fetchJSON('/api/launch/status').then(function (s) {
                    if (s) applyLaunch(s);
                }).catch(function () { /* ignore */ });
            }
        }).catch(function (e) {
            sound('error');
            showToast(t('bs_stop_game') + ': ' + errMsg(e), 'error');
        });
    }

    /* ==================== 设置视图 ==================== */

    function renderSettings() {
        var body = byId('bsSettingsBody');
        if (!body) return;
        if (global.BSSettings && typeof global.BSSettings.render === 'function') {
            global.BSSettings.render(body, state.settingsTab);
        }
    }

    function selectSettingsTab(tab) {
        if (['theme', 'platforms', 'inherit', 'about'].indexOf(tab) < 0) return;
        if (state.settingsTab !== tab) sound('click');
        state.settingsTab = tab;
        var tabs = document.querySelectorAll('#bsSettingsTabs .bs-tab');
        for (var i = 0; i < tabs.length; i++) {
            tabs[i].classList.toggle('bs-tab-active', tabs[i].getAttribute('data-tab') === tab);
        }
        renderSettings();
        if (!hasOverlay()) {
            var active = document.querySelector('#bsSettingsTabs .bs-tab.bs-tab-active');
            if (active && !focusElement(active)) {
                refreshFocus(['#bsSettingsTabs .bs-tab.bs-tab-active']);
            }
        }
    }

    function findGameForConfig(id) {
        if (state.detailGame && String(state.detailGame.id) === String(id)) {
            return {
                id: state.detailGame.id,
                name: state.detailGame.translatedName || state.detailGame.name || '',
                systemKey: state.detailGame.systemKey || '',
                platformId: state.detailGame.platformId
            };
        }
        var s = findSummaryById(id);
        if (s) {
            return { id: s.id, name: s.name || '', systemKey: s.systemKey || '', platformId: s.platformId };
        }
        return null;
    }

    function onGameConfigClick(el) {
        var id = el ? el.getAttribute('data-game-id') : '';
        var game = findGameForConfig(id);
        if (!game) return;
        if (global.BSSettings && typeof global.BSSettings.openGameConfig === 'function') {
            global.BSSettings.openGameConfig(game);
        }
    }

    /* ==================== 动作分发与返回 ==================== */

    function onActivate(el, action) {
        if (!el || !action) return false;
        if (global.BSSettings && typeof global.BSSettings.handleActivate === 'function') {
            if (global.BSSettings.handleActivate(el, action) === true) return true;
        }
        switch (action) {
            case 'splash-enter': enterFromSplash(); return true;
            case 'nav-view': navigate(el.getAttribute('data-nav') || 'platforms'); return true;
            case 'select-platform': selectPlatform(el.getAttribute('data-platform-id')); return true;
            case 'play': onPlayClick(el); return true;
            case 'play-detail': onPlayDetail(el); return true;
            case 'game-config': onGameConfigClick(el); return true;
            case 'page': onPage(el.getAttribute('data-page')); return true;
            case 'back': performBack(); return true;
            case 'steam-refresh': sound('click'); loadSteam(true); return true;
            case 'steam-play': onSteamPlay(el); return true;
            case 'local-add': openLocalEditor(null); return true;
            case 'local-edit': onLocalEdit(el); return true;
            case 'local-delete': onLocalDelete(el); return true;
            case 'local-save': saveLocalGame(); return true;
            case 'local-cancel': sound('back'); closeOverlay('localEditor'); return true;
            case 'local-play': onLocalPlay(el); return true;
            case 'launch-stop': onLaunchStop(); return true;
            case 'launch-close': closeOverlay('launch'); return true;
            case 'config-close': closeConfigOverlay(); return true;
            case 'settings-tab': selectSettingsTab(el.getAttribute('data-tab')); return true;
            case 'exit-bigscreen':
                sound('click');
                openOverlay('exitConfirm', '#bsExitConfirm [data-action="exit-confirm-no"]');
                return true;
            case 'exit-confirm-no': closeOverlay('exitConfirm'); return true;
            case 'exit-confirm-yes': doExit(); return true;
            case 'confirm-yes': onConfirmYes(); return true;
            case 'confirm-no': pendingDelete = null; closeOverlay('confirm'); return true;
            case 'toggle-fullscreen': toggleFullscreen(); return true;
            case 'lang': toggleLanguage(); return true;
            case 'app-refresh': refreshAllData(); return true;
            case 'platforms-reload': sound('click'); loadPlatforms(true); return true;
            default: return false;
        }
    }

    function performBack() {
        var top = overlayStack.length ? overlayStack[overlayStack.length - 1].name : null;
        if (top === 'splash') return;
        if (top === 'launch') {
            if (state.launchStatus && state.launchStatus.launching) return;
            closeOverlay('launch');
            return;
        }
        if (top === 'config') {
            closeConfigOverlay();
            sound('back');
            return;
        }
        if (top === 'localEditor' || top === 'confirm' || top === 'exitConfirm') {
            if (top === 'confirm') pendingDelete = null;
            sound('back');
            closeOverlay(top);
            return;
        }
        if (top) return;
        sound('back');
        var v = state.view || 'platforms';
        if (v === 'games' || v === 'steam' || v === 'local' || v === 'settings') {
            navigate('platforms');
        } else {
            openOverlay('exitConfirm', '#bsExitConfirm [data-action="exit-confirm-no"]');
        }
    }

    /* ==================== JCEF 桥 / 退出 / 全屏 ==================== */

    function hasCefQuery() {
        return typeof global.cefQuery === 'function';
    }

    function shellQuery(action, payload) {
        if (!hasCefQuery()) return false;
        var req = { action: action };
        if (payload && typeof payload === 'object') {
            Object.keys(payload).forEach(function (k) { req[k] = payload[k]; });
        }
        try {
            global.cefQuery({
                request: JSON.stringify(req),
                onSuccess: function () { /* ignore */ },
                onFailure: function () { /* ignore */ }
            });
            return true;
        } catch (e) {
            return false;
        }
    }

    function doExit() {
        closeOverlay('exitConfirm');
        if (shellQuery('exit')) return;
        try { global.close(); } catch (e) { /* ignore */ }
    }

    function toggleFullscreen() {
        if (shellQuery('toggleFullscreen')) return;
        try {
            if (document.fullscreenElement) {
                if (document.exitFullscreen) {
                    var p1 = document.exitFullscreen();
                    if (p1 && typeof p1.catch === 'function') p1.catch(function () { /* ignore */ });
                }
                return;
            }
            var el = document.documentElement;
            if (el.requestFullscreen) {
                var p2 = el.requestFullscreen();
                if (p2 && typeof p2.catch === 'function') {
                    p2.catch(function () { showToast(t('bs_fullscreen_manual'), 'warning'); });
                }
                return;
            }
        } catch (e) { /* fallthrough */ }
        showToast(t('bs_fullscreen_manual'), 'warning');
    }

    /* ==================== Splash 与入口 ==================== */

    function splashAllowed() {
        var layout = (Theme && typeof Theme.layout === 'function') ? Theme.layout() : {};
        if (layout && layout.splash && layout.splash.enabled === false) return false;
        try {
            if (global.sessionStorage && global.sessionStorage.getItem('bs_skip_splash') === '1') return false;
        } catch (e) { /* ignore */ }
        return true;
    }

    function enterFromSplash() {
        if (!stackHas('splash')) return;
        try {
            if (global.sessionStorage) global.sessionStorage.setItem('bs_skip_splash', '1');
        } catch (e) { /* ignore */ }
        closeOverlay('splash');
        sound('startup');
        routeFromHash();
        var p = loadPlatforms();
        if (p && typeof p.then === 'function') {
            p.then(function () {
                if (state.view !== 'platforms' || hasOverlay()) return;
                if (!Nav || !Nav.current || (Nav.current.closest && Nav.current.closest('#bsTopbar'))) {
                    var card = document.querySelector('#bsPlatformRail .bs-platform-card');
                    if (card) focusElement(card);
                }
            });
        }
    }

    function enterMain() {
        routeFromHash();
        loadPlatforms();
    }

    function startUi() {
        renderFkStatus();
        renderGamepadStatus();
        if (splashAllowed()) {
            openOverlay('splash', '[data-action="splash-enter"]');
            loadPlatforms();
        } else {
            enterMain();
            if (state.view === 'platforms') {
                var card = document.querySelector('#bsPlatformRail .bs-platform-card');
                if (card) focusElement(card);
            }
        }
    }

    /* ==================== 事件绑定与输入 ==================== */

    function isEditableTarget(el) {
        if (!el || !el.tagName) return false;
        var tag = String(el.tagName).toUpperCase();
        if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
        return !!el.isContentEditable;
    }

    function onDocumentClick(e) {
        if (stackHas('splash')) {
            var st = e.target;
            if (!(st && st.closest && st.closest('[data-focusable]'))) {
                enterFromSplash();
                return;
            }
        }
        var tgt = e.target;
        var el = (tgt && tgt.closest) ? tgt.closest('[data-focusable]') : null;
        if (!el) return;
        if (el.disabled) return;
        if (activeLayerEl && !activeLayerEl.contains(el)) return;
        var action = el.getAttribute('data-action') || '';
        if (!action) return;
        if (onActivate(el, action) === true) {
            e.preventDefault();
            e.stopPropagation();
        }
    }

    function onGlobalKeyDown(e) {
        if (stackHas('splash')) {
            var k = e.key;
            if (k === 'Shift' || k === 'Control' || k === 'Alt' || k === 'Meta' || k === 'Tab') return;
            e.preventDefault();
            e.stopPropagation();
            enterFromSplash();
            return;
        }
        if (e.key === 'Escape' && isEditableTarget(e.target)) {
            e.preventDefault();
            e.stopPropagation();
            if (overlayStack.length) {
                performBack();
                return;
            }
            try { e.target.blur(); } catch (err) { /* ignore */ }
            if (Nav && Nav.current === e.target) {
                try { Nav.current.classList.remove('bs-focused'); } catch (err2) { /* ignore */ }
                Nav.current = null;
            }
            if (state.view === 'settings' && Nav) {
                Nav.refresh({ prefer: '#bsSettingsTabs .bs-tab.bs-tab-active' });
            }
        }
    }

    function onFocusChanged(ev) {
        var el = ev && ev.detail ? ev.detail.element : null;
        if (!el || !el.tagName) return;
        var tag = String(el.tagName).toUpperCase();
        var type = String(el.type || '').toLowerCase();
        var isInput = (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') &&
            !(tag === 'INPUT' && type === 'file');
        if (isInput) {
            try { el.focus({ preventScroll: true }); } catch (e) {
                try { el.focus(); } catch (e2) { /* ignore */ }
            }
            try {
                if (tag !== 'SELECT' && typeof el.setSelectionRange === 'function' &&
                    ['text', 'search', 'url', 'tel', 'password', 'number', 'email', 'textarea'].indexOf(type) >= 0) {
                    var len = String(el.value || '').length;
                    el.setSelectionRange(len, len);
                }
            } catch (e3) { /* ignore */ }
        } else {
            var ae = document.activeElement;
            if (ae && ae !== el && ae !== document.body && isEditableTarget(ae)) {
                try { ae.blur(); } catch (e4) { /* ignore */ }
            }
        }
        if (el.closest) {
            var card = el.closest('.bs-game-card[data-game-id]');
            if (card) {
                var gid = card.getAttribute('data-game-id');
                if (gid) scheduleDetail(gid);
            }
        }
    }

    function onGamepadMenu() {
        if (hasOverlay()) return;
        var layout = (Theme && typeof Theme.layout === 'function') ? Theme.layout() : {};
        if (layout && layout.settings && layout.settings.visible === false) return;
        if (state.view !== 'settings') navigate('settings');
    }

    function bindEvents() {
        global.addEventListener('hashchange', function () {
            if (stackHas('splash')) return;
            applyView(viewFromHash() || 'platforms');
        });
        document.addEventListener('click', onDocumentClick);
        document.addEventListener('input', function (e) {
            if (global.BSSettings && typeof global.BSSettings.handleInput === 'function') {
                global.BSSettings.handleInput(e.target);
            }
        });
        document.addEventListener('change', function (e) {
            if (global.BSSettings && typeof global.BSSettings.handleChange === 'function') {
                global.BSSettings.handleChange(e.target);
            }
        });
        document.addEventListener('keydown', onGlobalKeyDown, true);
        document.addEventListener('bs:focus', onFocusChanged);
        document.addEventListener('bs:menu', onGamepadMenu);
        var form = byId('bsLocalForm');
        if (form) {
            form.addEventListener('submit', function (e) {
                e.preventDefault();
                saveLocalGame();
            });
            form.addEventListener('keydown', function (e) {
                if (e.key === 'Enter' && e.target && String(e.target.tagName).toUpperCase() === 'INPUT') {
                    e.preventDefault();
                    e.stopPropagation();
                    saveLocalGame();
                }
            });
        }
    }

    /* ==================== 状态栏 / 语言 / 重绘 ==================== */

    function renderFkStatus() {
        var box = byId('bsFkStatus');
        var txt = byId('bsFkText');
        var connected = !!(state.fk && state.fk.connected);
        if (box) {
            box.classList.toggle('bs-fk-on', connected);
            box.classList.toggle('bs-fk-off', !connected);
        }
        if (txt) {
            txt.textContent = connected ? t('bs_fk_connected') : t('bs_fk_disconnected');
            txt.setAttribute('data-i18n', connected ? 'bs_fk_connected' : 'bs_fk_disconnected');
        }
    }

    function renderGamepadStatus() {
        var box = byId('bsGamepadStatus');
        var txt = byId('bsGamepadText');
        var gp = state.gamepad || { connected: false };
        if (box) {
            box.classList.toggle('bs-gp-on', !!gp.connected);
            box.setAttribute('title', gp.connected
                ? (t('bs_gamepad_status') + ': ' + (gp.id || ''))
                : t('bs_gamepad_status'));
        }
        if (txt) {
            txt.textContent = gp.connected ? t('bs_gamepad_connected') : t('bs_gamepad_press_any');
            txt.setAttribute('data-i18n', gp.connected ? 'bs_gamepad_connected' : 'bs_gamepad_press_any');
        }
    }

    function onGamepadStatus(s) {
        state.gamepad = s || { connected: false, id: null, mapping: null };
        renderGamepadStatus();
    }

    function toggleLanguage() {
        if (!I18n || typeof I18n.cycleLanguage !== 'function') return;
        I18n.cycleLanguage();
        sound('toggle');
        rerenderAll();
    }

    function rerenderAll() {
        if (I18n && typeof I18n.apply === 'function') I18n.apply(document);
        renderFkStatus();
        renderGamepadStatus();
        var v = state.view;
        if (v === 'platforms') {
            renderPlatforms();
        } else if (v === 'games') {
            renderGames();
            renderDetail();
        } else if (v === 'steam') {
            renderSteam();
        } else if (v === 'local') {
            renderLocal();
        } else if (v === 'settings') {
            renderSettings();
        }
        if (stackHas('launch') && state.launchStatus) applyLaunch(state.launchStatus);
        if (stackHas('confirm') && pendingDelete) {
            var msg = byId('bsConfirmMessage');
            if (msg) msg.textContent = t('bs_local_delete_confirm', { name: pendingDelete.name || ('#' + pendingDelete.id) });
        }
        if (!hasOverlay()) {
            if (v === 'platforms') refreshFocus(['#bsPlatformRail .bs-platform-card', '#bsPlatformsView [data-focusable]']);
            else if (v === 'games') refreshFocus(['#bsGameGrid .bs-game-card', '#bsGamesView [data-focusable]']);
            else if (v === 'steam') refreshFocus(['#bsSteamGrid .bs-game-card', '#bsSteamView [data-focusable]']);
            else if (v === 'local') refreshFocus(['#bsLocalGrid .bs-game-card', '#bsLocalView [data-focusable]']);
            else if (v === 'settings') refreshFocus(['#bsSettingsTabs .bs-tab.bs-tab-active']);
        }
    }

    function refreshAllData() {
        sound('toggle');
        state.platformsLoaded = false;
        state.steam.loaded = false;
        state.steam.data = null;
        state.local.loaded = false;
        fetchJSON('/api/state').then(function (st) {
            if (st) applyState(st);
            showToast(t('bs_app_refresh'), 'success', 1600);
        }).catch(function (e) {
            showToast(t('bs_load_failed') + ': ' + errMsg(e), 'error');
        });
        loadPlatforms(true);
        if (state.view === 'steam') loadSteam(true);
        else if (state.view === 'local') loadLocal(true);
        else if (state.view === 'games') loadGames(state.games.page || 1);
        else if (state.view === 'platforms') renderPlatforms();
    }

    /* ==================== SSE ==================== */

    function parseEvent(ev) {
        try { return JSON.parse(ev.data); } catch (e) { return null; }
    }

    function connectEvents() {
        if (typeof global.EventSource !== 'function') return;
        if (eventSource) {
            try { eventSource.close(); } catch (e) { /* ignore */ }
            eventSource = null;
        }
        try {
            eventSource = new global.EventSource('/api/events', { withCredentials: true });
        } catch (e) {
            eventSource = null;
            return;
        }
        eventSource.addEventListener('state', function (ev) {
            var d = parseEvent(ev);
            if (d) applyState(d);
        });
        eventSource.addEventListener('config', function (ev) {
            var d = parseEvent(ev);
            if (d) applyConfig(d);
        });
        eventSource.addEventListener('launch', function (ev) {
            var d = parseEvent(ev);
            if (d) applyLaunch(d);
        });
        eventSource.addEventListener('local', function (ev) {
            var d = parseEvent(ev);
            if (!d) return;
            state.local.games = Array.isArray(d.games) ? d.games : [];
            state.local.loaded = true;
            state.local.loading = false;
            state.local.error = null;
            if (state.view === 'local') renderLocal();
        });
        eventSource.addEventListener('profile', function (ev) {
            var d = parseEvent(ev);
            if (d && global.BSSettings && typeof global.BSSettings.onProfileEvent === 'function') {
                global.BSSettings.onProfileEvent(d);
            }
        });
        eventSource.onerror = function () { /* 浏览器会自动重连 */ };
    }

    /* ==================== 配置 / 状态应用 ==================== */

    function normalizeConfig(cfg) {
        cfg = cfg || {};
        return {
            theme: (cfg.theme == null || cfg.theme === '') ? 'default' : String(cfg.theme),
            systems: Array.isArray(cfg.systems) ? cfg.systems.slice() : [],
            systemsRaw: (cfg.systemsRaw == null) ? '' : String(cfg.systemsRaw),
            fullscreen: cfg.fullscreen !== false,
            autostart: !!cfg.autostart,
            display: (cfg.display == null) ? -1 : Number(cfg.display)
        };
    }

    function syncPlatformEnabled() {
        var list = state.platforms || [];
        var systems = state.config.systems || [];
        for (var i = 0; i < list.length; i++) {
            var p = list[i];
            if (!p) continue;
            p.enabled = systems.length === 0 || systems.indexOf(String(p.systemKey || '')) >= 0;
        }
    }

    function applyConfig(cfg, opts) {
        opts = opts || {};
        var prev = state.config || {};
        var next = normalizeConfig(cfg);
        var themeChanged = String(prev.theme || '') !== String(next.theme);
        var systemsChanged = String(prev.systemsRaw == null ? '' : prev.systemsRaw) !== String(next.systemsRaw);
        state.config = next;
        if (themeChanged && !opts.skipTheme && Theme && typeof Theme.apply === 'function') {
            Theme.apply(next.theme).then(function () {
                if (state.view === 'games') {
                    var card = (Nav && Nav.current && Nav.current.closest)
                        ? Nav.current.closest('.bs-game-card[data-game-id]') : null;
                    if (card) scheduleDetail(card.getAttribute('data-game-id'));
                    else renderDetail();
                }
            }).catch(function (e) {
                showToast(t('bs_theme_apply_failed') + ': ' + errMsg(e), 'error');
            });
        }
        if (systemsChanged && state.platforms.length) syncPlatformEnabled();
        if (systemsChanged) {
            if (state.view === 'platforms') {
                renderPlatforms();
                refreshFocus(['#bsPlatformRail .bs-platform-card', '#bsPlatformsView [data-focusable]']);
            } else if (state.view === 'games') {
                var p = findPlatformById(state.currentPlatformId);
                if (!platformAvailable(p)) {
                    state.currentPlatformId = '';
                    storePlatformId('');
                    navigate('platforms');
                }
            }
        }
        if (state.view === 'settings' && global.BSSettings && typeof global.BSSettings.onConfigEvent === 'function') {
            global.BSSettings.onConfigEvent(next, prev);
        }
    }

    function applyState(st, opts) {
        opts = opts || {};
        if (!st) return;
        state.version = st.version || state.version || '';
        var prevConnected = !!(state.fk && state.fk.connected);
        state.fk = st.fk || {};
        state.retroArch = st.retroArch || {};
        var connected = !!state.fk.connected;
        renderFkStatus();
        applyConfig(st.config, { skipTheme: !!opts.skipTheme });
        applyLaunch(st.launch);
        if (!connected && prevConnected) {
            state.platforms = [];
            state.platformsLoaded = true;
            state.platformsLoading = false;
            state.platformsError = null;
            state.platformsConnected = false;
            state.platformsMessage = state.fk.message || '';
            if (state.view === 'platforms') {
                renderPlatforms();
                refreshFocus(['#bsPlatformsView [data-focusable]']);
            } else if (state.view === 'games') {
                navigate('platforms');
            }
        } else if (connected && !prevConnected) {
            state.platformsLoaded = false;
            loadPlatforms(true);
        }
    }

    /* ==================== 初始化 ==================== */

    function boot() {
        installLayerFilter();
        if (Nav && typeof Nav.init === 'function') {
            Nav.init({ onActivate: onActivate, onBack: performBack });
        }
        if (global.BSGamepad && typeof global.BSGamepad.init === 'function') {
            global.BSGamepad.init({ onStatus: onGamepadStatus });
        }
        bindEvents();
        if (Theme && typeof Theme.updateScale === 'function') Theme.updateScale();
        fetchJSON('/api/state').then(function (st) {
            var themeId = (st && st.config && st.config.theme) ? st.config.theme : 'default';
            var themeReady = (Theme && typeof Theme.apply === 'function')
                ? Theme.apply(themeId).catch(function () { /* theme.js 已回退 default */ })
                : Promise.resolve();
            applyState(st || {}, { skipTheme: true });
            themeReady.then(function () {
                connectEvents();
                startUi();
            });
        }).catch(function (e) {
            state.fk = { connected: false, state: 'ERROR', message: errMsg(e) };
            renderFkStatus();
            renderGamepadStatus();
            connectEvents();
            startUi();
            showToast(t('bs_load_failed') + ': ' + errMsg(e), 'error');
        });
    }

    global.BS = {
        state: state,
        fetchJSON: fetchJSON,
        showToast: showToast,
        esc: esc,
        t: t,
        applyConfig: applyConfig,
        applyState: applyState,
        renderFkStatus: renderFkStatus,
        renderSettings: renderSettings,
        applyView: applyView,
        navigate: navigate,
        loadPlatforms: loadPlatforms,
        openOverlay: openOverlay,
        closeOverlay: closeOverlay,
        hasOverlay: hasOverlay,
        onPlatformIconError: onPlatformIconError,
        onCoverError: onCoverError,
        onDetailMediaError: onDetailMediaError,
        rerenderAll: rerenderAll,
        launchFkGame: launchFkGame
    };

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', boot);
    } else {
        boot();
    }
})(window);
