/**
 * settings.js — 大屏设置视图（主题 / 可玩平台 / 核心·BIOS 继承 / 关于）+ 游戏配置覆盖层
 *
 * 对外接口（由 bigscreen.js 调用）：
 *   BSSettings.render(container, tab)      渲染某个设置标签页
 *   BSSettings.handleActivate(el, action)  处理本模块的 data-action；返回 true 表示已消费
 *   BSSettings.handleInput(target)         input 事件（附加参数、BIOS 自定义、游戏搜索）
 *   BSSettings.handleChange(target)        change 事件（导入文件、BIOS 自定义失焦）
 *   BSSettings.onConfigEvent(cfg, prev)    SSE config 到达时按需刷新当前标签页
 *   BSSettings.onProfileEvent(data)        SSE profile 到达时刷新覆盖率
 *   BSSettings.openGameConfig(game)        打开游戏级核心/BIOS 配置覆盖层
 *   BSSettings.closeGameConfig()           关闭时清理状态
 *
 * 依赖全局 BS（bigscreen.js）提供的 fetchJSON / showToast / applyConfig / openOverlay 等。
 */
(function (global) {
    'use strict';

    var S = {
        tab: 'theme',
        container: null,

        // theme tab
        _themes: null,
        _themesLoading: false,
        _themesError: null,

        // platforms tab
        _platforms: null,
        _platformsLoaded: false,
        _platformsLoading: false,
        _platformsError: null,
        _platformsConnected: true,
        _platformsMessage: '',

        // inherit tab
        _inheritReady: false,
        _inheritLoading: false,
        _catalog: null,
        _platformsAll: null,
        _profile: null,
        _scope: 'system',
        _systemKey: '',
        _platformId: '',
        _platformSystemKey: '',
        _pickerPlatformId: '',
        _pickerGames: null,
        _pickerTotal: null,
        _pickerLoading: false,
        _pickerError: null,
        _pickerReq: 0,
        _gameSearch: '',
        _gameId: '',
        _gameSystemKey: '',
        _gamePlatformId: '',
        _gameName: '',
        _resolve: null,
        _resolveKey: null,
        _resolveLoading: false,
        _resolveError: null,
        _draft: null,
        _dirty: false,
        _showPaste: false,

        // game config overlay
        _configOpen: false,
        _gameConfig: null,
        _gcSeq: 0
    };

    var saving = false;
    var platformBusy = false;
    var themeBusy = false;
    var searchTimer = null;

    /* ==================== 小工具 ==================== */

    function T(key, vars) {
        if (global.I18n && typeof global.I18n.t === 'function') return global.I18n.t(key, vars);
        return key;
    }

    function E(v) {
        return String(v == null ? '' : v)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    function BS() { return global.BS || {}; }

    function toast(msg, kind, ms) {
        if (global.BS && typeof global.BS.showToast === 'function') global.BS.showToast(msg, kind, ms);
    }

    function sound(name) {
        try {
            if (global.SoundEngine && typeof global.SoundEngine.play === 'function') global.SoundEngine.play(name);
        } catch (e) { /* ignore */ }
    }

    function fetchJSON(url, opts) {
        if (global.BS && typeof global.BS.fetchJSON === 'function') return global.BS.fetchJSON(url, opts);
        return Promise.reject(new Error('BS not ready'));
    }

    function onSettingsView() {
        var st = (global.BS && global.BS.state) || null;
        if (st && st.view && st.view !== 'settings') return false;
        return true;
    }

    function cssAttr(v) {
        return String(v == null ? '' : v).replace(/\\/g, '\\\\').replace(/"/g, '\\"');
    }

    function eqi(a, b) {
        return String(a == null ? '' : a).trim().toLowerCase() === String(b == null ? '' : b).trim().toLowerCase();
    }

    function splitCsv(v) {
        var out = [];
        var parts = String(v == null ? '' : v).split(',');
        for (var i = 0; i < parts.length; i++) {
            var s = parts[i].trim();
            if (s) out.push(s);
        }
        return out;
    }

    function listHas(list, name) {
        for (var i = 0; i < list.length; i++) {
            if (eqi(list[i], name)) return true;
        }
        return false;
    }

    function mergeUnique(a, b) {
        var out = [];
        function push(arr) {
            if (!arr) return;
            for (var i = 0; i < arr.length; i++) {
                var v = arr[i] == null ? '' : String(arr[i]).trim();
                if (v && !listHas(out, v)) out.push(v);
            }
        }
        push(a);
        push(b);
        return out;
    }

    function optContained(list, name) {
        return listHas(list, name);
    }

    /* ==================== 入口：render ==================== */

    function render(container, tab) {
        if (!container) return;
        S.container = container;
        S.tab = tab || S.tab || 'theme';
        renderActiveTab(null);
    }

    function renderActiveTab(preferSel) {
        if (!S.container) return;
        if (!onSettingsView()) return;
        var container = S.container;
        if (S.tab === 'theme') {
            renderTheme(container);
        } else if (S.tab === 'platforms') {
            renderPlatforms(container);
        } else if (S.tab === 'inherit') {
            renderInherit(preferSel);
            return;
        } else if (S.tab === 'about') {
            renderAbout(container);
        } else {
            renderTheme(container);
        }
        if (global.I18n) global.I18n.apply(container);
        refreshNav(preferSel);
    }

    function refreshNav(preferSel) {
        if (!global.BSNav) return;
        if (global.BS && typeof global.BS.hasOverlay === 'function' && global.BS.hasOverlay()) return;
        global.BSNav.refresh(preferSel ? { prefer: preferSel } : undefined);
    }

    function rerenderSettings(preferSel) {
        renderActiveTab(preferSel || null);
    }

    function selectorIn(rootSel, action, attr, value) {
        return rootSel + ' [data-action="' + action + '"]' + (attr ? '[' + attr + '="' + cssAttr(value) + '"]' : '');
    }

    /* ==================== 主题标签页 ==================== */

    function currentThemeId() {
        var cfg = (global.BS && global.BS.state && global.BS.state.config) || {};
        return cfg.theme || 'default';
    }

    function validateUrl(url) {
        if (typeof url !== 'string') return '';
        return url;
    }

    function ensureThemes(force) {
        if (S._themes && !force) return;
        if (S._themesLoading) return;
        S._themesLoading = true;
        S._themesError = null;
        fetchJSON('/api/themes').then(function (data) {
            S._themesLoading = false;
            S._themes = (data && Array.isArray(data.themes)) ? data.themes : [];
            if (S.tab === 'theme') rerenderSettings();
        }).catch(function (e) {
            S._themesLoading = false;
            S._themesError = (e && e.message) ? e.message : String(e);
            if (S.tab === 'theme') rerenderSettings();
        });
    }

    function refreshThemes() {
        S._themes = null;
        S._themesError = null;
        ensureThemes(true);
        if (S.tab === 'theme') rerenderSettings(selectorIn('#bsSettingsBody', 'theme-refresh'));
    }

    function themeName(id) {
        var list = S._themes || [];
        for (var i = 0; i < list.length; i++) {
            if (list[i] && list[i].id === id) return list[i].name || id;
        }
        return id;
    }

    function applyTheme(id) {
        if (!id || themeBusy) return;
        var name = themeName(id);
        themeBusy = true;
        fetchJSON('/api/config', { method: 'PUT', body: { theme: id } }).then(function (cfg) {
            themeBusy = false;
            sound('toggle');
            if (global.BS && typeof global.BS.applyConfig === 'function') global.BS.applyConfig(cfg);
            toast(T('bs_theme_applied', { name: name }), 'success');
        }).catch(function (e) {
            themeBusy = false;
            sound('error');
            toast(T('bs_theme_apply_failed') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    function themeCardHtml(t, currentId) {
        if (!t) return '';
        var id = t.id || '';
        var isCurrent = !!id && id === currentId;
        var isError = !!t.error || !id;
        var cls = 'bs-theme-card' + (isCurrent ? ' bs-theme-current' : '') + (isError ? ' bs-theme-error' : '');
        var html = '<button type="button" class="' + cls + '"' + (isError ? ' disabled' : ' data-focusable') +
            ' data-action="theme-apply" data-theme-id="' + E(id) + '">';
        html += '<div class="bs-theme-name">' + E(t.name || id) + '</div>';
        html += '<div class="bs-theme-meta">';
        if (isCurrent) html += '<span class="bs-tag bs-tag-accent">' + E(T('bs_theme_current')) + '</span>';
        html += '<span class="bs-tag">' + E(t.builtin ? T('bs_theme_builtin') : T('bs_theme_user')) + '</span>';
        if (t.extends) html += '<span class="bs-tag">extends ' + E(t.extends) + '</span>';
        if (t.hasCss) html += '<span class="bs-tag">' + E(T('bs_theme_css')) + '</span>';
        if (isError) html += '<span class="bs-tag bs-tag-danger">' + E(T('bs_theme_invalid')) + '</span>';
        if (t.version) html += '<span>v' + E(t.version) + '</span>';
        if (t.author) html += '<span>' + E(t.author) + '</span>';
        html += '</div>';
        if (t.error) html += '<div class="bs-theme-desc">' + E(t.error) + '</div>';
        else if (t.description) html += '<div class="bs-theme-desc">' + E(t.description) + '</div>';
        html += '</button>';
        return html;
    }

    function renderTheme(container) {
        if (!S._themes && !S._themesLoading && !S._themesError) ensureThemes(false);
        var currentId = currentThemeId();
        var html = '<div class="bs-set-section">';
        html += '<div class="bs-set-row">';
        html += '<div class="bs-setting-item"><span class="bs-setting-label">' + E(T('bs_theme_current')) + '</span>' +
            '<span class="bs-setting-value">' + E(themeName(currentId)) + '</span></div>';
        html += '<div class="bs-setting-actions"><button type="button" class="bs-btn bs-btn-small" data-focusable data-action="theme-refresh">' +
            E(T('bs_theme_refresh')) + '</button></div>';
        html += '</div>';
        html += '<div class="bs-set-hint">' + E(T('bs_theme_hint')) + '</div>';
        if (S._themesLoading && !S._themes) {
            html += '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
        } else if (S._themesError) {
            html += '<div class="bs-error">' + E(S._themesError) + '</div>';
        } else if (!S._themes || !S._themes.length) {
            html += '<div class="bs-set-hint">' + E(T('bs_theme_invalid')) + '</div>';
        } else {
            html += '<div class="bs-theme-grid">';
            for (var i = 0; i < S._themes.length; i++) html += themeCardHtml(S._themes[i], currentId);
            html += '</div>';
        }
        html += '</div>';
        container.innerHTML = html;
    }

    /* ==================== 可玩平台标签页 ==================== */

    function ensurePlatformsTab(force) {
        if (S._platforms && !force) return;
        if (S._platformsLoading) return;
        S._platformsLoading = true;
        S._platformsError = null;
        fetchJSON('/api/platforms').then(function (data) {
            S._platformsLoading = false;
            S._platforms = (data && Array.isArray(data.platforms)) ? data.platforms : [];
            S._platformsConnected = !data || data.connected !== false;
            S._platformsMessage = (data && data.message) ? data.message : '';
            S._platformsLoaded = true;
            if (S.tab === 'platforms') rerenderSettings();
        }).catch(function (e) {
            S._platformsLoading = false;
            S._platformsError = (e && e.message) ? e.message : String(e);
            if (S.tab === 'platforms') rerenderSettings();
        });
    }

    function reloadPlatformsTab() {
        S._platforms = null;
        S._platformsError = null;
        ensurePlatformsTab(true);
        if (S.tab === 'platforms') rerenderSettings();
    }

    function syncPlatformsEnabled(cfg) {
        var systems = (cfg && cfg.systems) || [];
        var list = S._platforms || [];
        for (var i = 0; i < list.length; i++) {
            var p = list[i];
            if (!p) continue;
            p.enabled = systems.length === 0 || systems.indexOf(p.systemKey) >= 0;
        }
    }

    function platformRowHtml(p) {
        if (!p) return '';
        var name = p.name || ('#' + p.id);
        var icon = p.iconUrl
            ? '<img class="bs-platform-icon" src="' + E(p.iconUrl) + '" alt="" loading="lazy" onerror="BS.onPlatformIconError(this)">'
            : '<span class="bs-platform-emoji">🎮</span>';
        var stateCls, stateText;
        if (p.playable) {
            stateCls = 'ok'; stateText = T('bs_platform_playable');
        } else if (!p.supported) {
            stateCls = 'danger'; stateText = T('bs_platform_unsupported');
        } else {
            stateCls = 'warn'; stateText = T('bs_platform_no_core');
        }
        var enabled = !!p.enabled;
        var chip;
        if (!p.playable) {
            chip = '<button type="button" class="bs-chip" disabled>' + E(enabled ? T('bs_platform_enabled') : T('bs_platform_disabled')) + '</button>';
        } else {
            chip = '<button type="button" class="bs-chip' + (enabled ? ' bs-chip-active' : '') + '" data-focusable data-action="platform-toggle"' +
                ' data-platform-id="' + E(p.id) + '" data-system-key="' + E(p.systemKey || '') + '">' +
                E(enabled ? T('bs_platform_enabled') : T('bs_platform_disabled')) + '</button>';
        }
        return '<div class="bs-platform-row">' +
            '<div class="bs-platform-row-icon">' + icon + '</div>' +
            '<div class="bs-platform-row-name">' + E(name) + '</div>' +
            '<div class="bs-platform-row-state ' + stateCls + '">' + E(stateText) + '</div>' +
            chip + '</div>';
    }

    function renderPlatforms(container) {
        if (!S._platforms && !S._platformsLoading && !S._platformsError) ensurePlatformsTab(false);
        var cfg = (global.BS && global.BS.state && global.BS.state.config) || {};
        var linked = S._platformsConnected !== false;
        var html = '<div class="bs-set-section">';
        html += '<div class="bs-set-row">';
        html += '<div class="bs-setting-item"><span class="bs-setting-label">' + E(T('bs_platforms_title')) + '</span>' +
            '<span class="bs-setting-value">' + E((cfg.systems && cfg.systems.length) ? '' : T('bs_platforms_all_hint')) + '</span></div>';
        html += '<div class="bs-setting-actions">' +
            '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="platforms-all">' + E(T('bs_platform_all')) + '</button>' +
            '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="platforms-reload">' + E(T('bs_retry')) + '</button>' +
            '</div>';
        html += '</div>';
        html += '<div class="bs-set-hint">' + E(T('bs_platforms_hint')) + '</div>';
        if (S._platformsError) {
            html += '<div class="bs-error">' + E(S._platformsError) + '</div>';
        } else if (!S._platforms) {
            html += '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
        } else if (!linked) {
            html += '<div class="bs-empty-hint"><div class="bs-empty-text">' + E(T('bs_fk_disconnected')) + '</div>' +
                '<div class="bs-set-hint">' + E(S._platformsMessage || T('bs_fk_disconnected_hint')) + '</div></div>';
        } else if (!S._platforms.length) {
            html += '<div class="bs-set-hint">' + E(T('bs_platforms_empty')) + '</div>';
        } else {
            html += '<div class="bs-platform-rows">';
            for (var i = 0; i < S._platforms.length; i++) html += platformRowHtml(S._platforms[i]);
            html += '</div>';
        }
        html += '</div>';
        container.innerHTML = html;
    }

    function playableSystemKeys() {
        var list = S._platforms || [];
        var out = [];
        for (var i = 0; i < list.length; i++) {
            var p = list[i];
            if (p && p.playable && p.systemKey && out.indexOf(p.systemKey) < 0) out.push(p.systemKey);
        }
        return out;
    }

    function togglePlatform(systemKey, platformId) {
        if (!systemKey || platformBusy) return;
        platformBusy = true;
        var cfg = (global.BS && global.BS.state && global.BS.state.config) || {};
        var playableKeys = playableSystemKeys();
        var set = {};
        if (cfg.systems && cfg.systems.length) {
            for (var i = 0; i < cfg.systems.length; i++) set[cfg.systems[i]] = true;
        } else {
            for (var j = 0; j < playableKeys.length; j++) set[playableKeys[j]] = true;
        }
        if (set[systemKey]) delete set[systemKey];
        else set[systemKey] = true;
        var arr = Object.keys(set);
        var allOn = playableKeys.length > 0;
        for (var k = 0; k < playableKeys.length; k++) {
            if (!set[playableKeys[k]]) { allOn = false; break; }
        }
        var hasExtra = false;
        for (var m = 0; m < arr.length; m++) {
            if (playableKeys.indexOf(arr[m]) < 0) { hasExtra = true; break; }
        }
        var payload = (allOn && !hasExtra) ? [] : arr;
        fetchJSON('/api/config', { method: 'PUT', body: { systems: payload } }).then(function (out) {
            platformBusy = false;
            sound('toggle');
            if (global.BS && typeof global.BS.applyConfig === 'function') global.BS.applyConfig(out);
            toast(T('bs_platforms_saved'), 'success');
            if (platformId != null && global.BSNav && S.tab === 'platforms') {
                global.BSNav.refresh({ prefer: selectorIn('#bsSettingsBody', 'platform-toggle', 'data-platform-id', platformId) });
            }
        }).catch(function (e) {
            platformBusy = false;
            sound('error');
            toast(T('bs_error_generic') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    function enableAllPlatforms() {
        if (platformBusy) return;
        platformBusy = true;
        fetchJSON('/api/config', { method: 'PUT', body: { systems: [] } }).then(function (out) {
            platformBusy = false;
            sound('toggle');
            if (global.BS && typeof global.BS.applyConfig === 'function') global.BS.applyConfig(out);
            toast(T('bs_platforms_saved'), 'success');
            if (S.tab === 'platforms') rerenderSettings(selectorIn('#bsSettingsBody', 'platforms-all'));
        }).catch(function (e) {
            platformBusy = false;
            sound('error');
            toast(T('bs_error_generic') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    /* ==================== 核心 / BIOS 继承标签页 ==================== */

    function inheritableSystems() {
        var list = S._catalog || [];
        var out = [];
        for (var i = 0; i < list.length; i++) {
            if (list[i] && list[i].fkMapped) out.push(list[i]);
        }
        return out;
    }

    function findSystem(key) {
        var list = inheritableSystems();
        for (var i = 0; i < list.length; i++) {
            if (list[i].key === key) return list[i];
        }
        return null;
    }

    function findPlatformById(id) {
        var list = S._platformsAll || [];
        for (var i = 0; i < list.length; i++) {
            if (String(list[i].id) === String(id)) return list[i];
        }
        return null;
    }

    function fkDisconnectedText() {
        return T('bs_fk_disconnected') + (S._platformsMessage ? ' · ' + S._platformsMessage : '');
    }

    function ensureInheritData() {
        var p1 = fetchJSON('/api/catalog').then(function (d) {
            S._catalog = (d && Array.isArray(d.systems)) ? d.systems : [];
        });
        var p2 = fetchJSON('/api/platforms').then(function (d) {
            S._platformsAll = (d && Array.isArray(d.platforms)) ? d.platforms : [];
            S._platformsConnected = !d || d.connected !== false;
            S._platformsMessage = (d && d.message) ? d.message : '';
        });
        var p3 = fetchJSON('/api/profile').then(function (d) { S._profile = d; });
        return Promise.all([p1, p2, p3]);
    }

    function renderInherit(focusSel) {
        if (!S.container) return;
        if (!onSettingsView()) return;
        if (!S._inheritReady) {
            S.container.innerHTML = '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
            if (!S._inheritLoading) {
                S._inheritLoading = true;
                ensureInheritData().then(function () {
                    S._inheritLoading = false;
                    S._inheritReady = true;
                    renderInherit();
                }).catch(function (e) {
                    S._inheritLoading = false;
                    S.container.innerHTML = '<div class="bs-error">' + E((e && e.message) ? e.message : String(e)) + '</div>';
                    refreshNav(null);
                });
            }
            return;
        }
        applyDefaults();
        S.container.innerHTML = inheritHtml();
        if (global.I18n) global.I18n.apply(S.container);
        renderPanel(null);
        ensureResolve(false);
        if (S._scope === 'game') {
            if (S._pickerGames === null && !S._pickerLoading && S._pickerPlatformId) loadPickerGames();
            else updateGameChips();
        }
        refreshNav(focusSel || null);
    }

    function applyDefaults() {
        if (S._scope === 'system') {
            var systems = inheritableSystems();
            if (!S._systemKey || !findSystem(S._systemKey)) {
                S._systemKey = systems.length ? systems[0].key : '';
            }
        } else if (S._scope === 'platform') {
            var plats = S._platformsAll || [];
            if (!S._platformId || !findPlatformById(S._platformId)) {
                var p = plats.length ? plats[0] : null;
                S._platformId = p ? String(p.id) : '';
                S._platformSystemKey = p ? (p.systemKey || '') : '';
            }
        } else {
            var plats2 = S._platformsAll || [];
            if (!S._pickerPlatformId || !findPlatformById(S._pickerPlatformId)) {
                S._pickerPlatformId = plats2.length ? String(plats2[0].id) : '';
                S._pickerGames = null;
                S._pickerTotal = null;
                S._pickerError = null;
            }
            if (S._gameId && String(S._gamePlatformId) !== String(S._pickerPlatformId)) {
                S._gameId = ''; S._gameSystemKey = ''; S._gamePlatformId = ''; S._gameName = '';
            }
        }
    }

    function inheritHtml() {
        var html = '<div class="bs-set-section">';
        html += '<div class="bs-set-hint">' + E(T('bs_inherit_hint')) + '</div>';
        html += '<div class="bs-inherit-scope">';
        html += '<div class="bs-chips">';
        var scopes = [['system', 'bs_layer_system'], ['platform', 'bs_layer_platform'], ['game', 'bs_layer_game']];
        for (var i = 0; i < scopes.length; i++) {
            html += '<button type="button" class="bs-chip' + (S._scope === scopes[i][0] ? ' bs-chip-active' : '') +
                '" data-focusable data-action="inherit-scope" data-scope="' + scopes[i][0] + '">' + E(T(scopes[i][1])) + '</button>';
        }
        html += '</div>';
        if (S._scope === 'system') html += systemTargetsHtml();
        else if (S._scope === 'platform') html += platformTargetsHtml();
        else html += gameTargetsHtml();
        html += '</div>';
        html += '<div id="bsInheritPanel" class="bs-inherit-panel"></div>';
        html += inheritFooterHtml();
        html += '</div>';
        return html;
    }

    function systemTargetsHtml() {
        var systems = inheritableSystems();
        if (!systems.length) return '<div class="bs-set-hint">' + E(T('bs_inherit_no_systems')) + '</div>';
        var html = '<div class="bs-inherit-targets">';
        for (var i = 0; i < systems.length; i++) {
            var s = systems[i];
            html += '<button type="button" class="bs-chip' + (s.key === S._systemKey ? ' bs-chip-active' : '') +
                '" data-focusable data-action="inherit-pick" data-kind="system" data-key="' + E(s.key) + '">' +
                E(s.name || s.key) + '</button>';
        }
        return html + '</div>';
    }

    function platformTargetsHtml() {
        if (S._platformsConnected === false) return '<div class="bs-set-hint">' + E(fkDisconnectedText()) + '</div>';
        var plats = S._platformsAll || [];
        if (!plats.length) return '<div class="bs-set-hint">' + E(T('bs_inherit_no_platforms')) + '</div>';
        var html = '<div class="bs-inherit-targets">';
        for (var i = 0; i < plats.length; i++) {
            var p = plats[i];
            if (!p) continue;
            html += '<button type="button" class="bs-chip' + (String(p.id) === String(S._platformId) ? ' bs-chip-active' : '') +
                '" data-focusable data-action="inherit-pick" data-kind="platform" data-id="' + E(p.id) +
                '" data-system-key="' + E(p.systemKey || '') + '">' + E(p.name || ('#' + p.id)) + '</button>';
        }
        return html + '</div>';
    }

    function gameTargetsHtml() {
        if (S._platformsConnected === false) return '<div class="bs-set-hint">' + E(fkDisconnectedText()) + '</div>';
        var plats = S._platformsAll || [];
        if (!plats.length) return '<div class="bs-set-hint">' + E(T('bs_inherit_no_platforms')) + '</div>';
        var html = '<div class="bs-chips">';
        for (var i = 0; i < plats.length; i++) {
            var p = plats[i];
            if (!p) continue;
            html += '<button type="button" class="bs-chip' + (String(p.id) === String(S._pickerPlatformId) ? ' bs-chip-active' : '') +
                '" data-focusable data-action="inherit-pick" data-kind="game-platform" data-id="' + E(p.id) +
                '" data-system-key="' + E(p.systemKey || '') + '">' + E(p.name || ('#' + p.id)) + '</button>';
        }
        html += '</div>';
        html += '<div class="bs-inherit-targets">';
        html += '<input id="bsGameSearch" class="bs-input bs-inherit-search" type="search" data-focusable' +
            ' placeholder="' + E(T('bs_inherit_pick_game_hint')) + '" value="' + E(S._gameSearch || '') + '">';
        html += '<span id="bsGameCountHint" class="bs-inherit-subhint">' + E(gameCountHint()) + '</span>';
        html += '</div>';
        html += '<div id="bsGameChips" class="bs-inherit-targets bs-game-chips">' + gameChipsHtml() + '</div>';
        return html;
    }

    function gameCountHint() {
        if (S._pickerLoading) return T('bs_loading');
        if (S._pickerError) return '';
        if (S._pickerGames) {
            var total = (S._pickerTotal != null) ? S._pickerTotal : S._pickerGames.length;
            return total + ' ' + T('bs_games_unit');
        }
        return '';
    }

    function gameChipsHtml() {
        if (S._pickerLoading) return '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
        if (S._pickerError) return '<div class="bs-error">' + E(S._pickerError) + '</div>';
        var games = S._pickerGames || [];
        if (!games.length) return '<div class="bs-set-hint">' + E(T('bs_inherit_no_games')) + '</div>';
        var p = findPlatformById(S._pickerPlatformId);
        var pk = p ? (p.systemKey || '') : '';
        var html = '';
        for (var i = 0; i < games.length; i++) {
            var g = games[i];
            if (!g) continue;
            var gid = String(g.id);
            var active = gid === String(S._gameId);
            html += '<button type="button" class="bs-chip' + (active ? ' bs-chip-active' : '') + '" data-focusable' +
                ' data-action="inherit-pick" data-kind="game" data-id="' + E(gid) +
                '" data-platform-id="' + E(g.platformId != null ? g.platformId : S._pickerPlatformId) +
                '" data-system-key="' + E(g.systemKey || pk) + '" data-name="' + E(g.name || '') + '">' +
                E(g.name || ('#' + gid)) + '</button>';
        }
        return html;
    }

    function updateGameChips() {
        var box = document.getElementById('bsGameChips');
        if (box) box.innerHTML = gameChipsHtml();
        var hint = document.getElementById('bsGameCountHint');
        if (hint) hint.textContent = gameCountHint();
    }

    function loadPickerGames() {
        var pid = S._pickerPlatformId;
        if (!pid) return Promise.resolve();
        var reqId = ++S._pickerReq;
        S._pickerLoading = true;
        S._pickerError = null;
        updateGameChips();
        var q = 'platformId=' + encodeURIComponent(pid) + '&pageSize=200';
        var search = (S._gameSearch || '').trim();
        if (search) q += '&search=' + encodeURIComponent(search);
        return fetchJSON('/api/games?' + q).then(function (data) {
            if (reqId !== S._pickerReq) return;
            S._pickerLoading = false;
            S._pickerGames = (data && Array.isArray(data.games)) ? data.games : [];
            S._pickerTotal = (data && data.total != null) ? data.total : S._pickerGames.length;
            updateGameChips();
        }).catch(function (e) {
            if (reqId !== S._pickerReq) return;
            S._pickerLoading = false;
            S._pickerError = (e && e.message) ? e.message : String(e);
            updateGameChips();
        });
    }

    function onGameSearchInput(value) {
        S._gameSearch = String(value == null ? '' : value);
        if (searchTimer) global.clearTimeout(searchTimer);
        searchTimer = global.setTimeout(function () {
            searchTimer = null;
            loadPickerGames();
        }, 300);
    }

    function inheritFooterHtml() {
        var cov = (S._profile && S._profile.coverage) || {};
        var covText = T('bs_profile_coverage', {
            systems: cov.systems || 0, platforms: cov.platforms || 0, games: cov.games || 0
        });
        var html = '';
        html += '<div class="bs-inherit-foot">';
        html += '<span id="bsInheritCoverage" class="bs-inherit-subhint">' + E(covText) + '</span>';
        html += '<div class="bs-inherit-actions">';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="profile-export">' + E(T('bs_profile_export')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="profile-import">' + E(T('bs_profile_import')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="profile-paste">' + E(T('bs_profile_paste')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="inherit-reset">' + E(T('bs_inherit_reset')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small bs-btn-primary" data-focusable data-action="inherit-save">' + E(T('bs_inherit_save')) + '</button>';
        html += '</div></div>';
        html += '<div id="bsPasteArea" class="bs-set-section' + (S._showPaste ? '' : ' hidden') + '">';
        html += '<textarea id="bsProfilePaste" class="bs-textarea" data-focusable rows="6" placeholder="' + E(T('bs_profile_paste')) + '"></textarea>';
        html += '<div class="bs-inherit-actions">';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="profile-paste-cancel">' + E(T('bs_cancel')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small bs-btn-primary" data-focusable data-action="profile-paste-confirm">' + E(T('bs_import')) + '</button>';
        html += '</div></div>';
        html += '<input type="file" id="bsProfileImportFile" accept=".json,application/json" class="hidden">';
        return html;
    }

    /* ---------- 层引用与草稿 ---------- */

    function currentTarget() {
        if (S._scope === 'system') {
            return S._systemKey ? { systemKey: S._systemKey } : null;
        }
        if (S._scope === 'platform') {
            return (S._platformId && S._platformSystemKey)
                ? { systemKey: S._platformSystemKey, platformId: S._platformId } : null;
        }
        if (S._scope === 'game') {
            return (S._gameId && S._gameSystemKey)
                ? { systemKey: S._gameSystemKey, platformId: S._gamePlatformId || S._pickerPlatformId, gameId: S._gameId } : null;
        }
        return null;
    }

    function resolveKeyOf(target) {
        return [S._scope, target.systemKey || '', target.platformId || '', target.gameId || ''].join('|');
    }

    function draftFromResolve(resolve, scope) {
        if (!resolve) return { core: '', fullscreen: null, extraArgs: '', bios: {} };
        var coreObj = resolve.core || {};
        var fsObj = resolve.fullscreen || {};
        var argsObj = resolve.extraArgs || {};
        var core = scope === 'game' ? (coreObj.game || '') : (scope === 'platform' ? (coreObj.platform || '') : (coreObj.system || ''));
        var fsRaw = scope === 'game' ? fsObj.game : (scope === 'platform' ? fsObj.platform : fsObj.system);
        var fs = (fsRaw === true || fsRaw === false) ? fsRaw : null;
        var args = scope === 'game' ? (argsObj.game || '') : (scope === 'platform' ? (argsObj.platform || '') : (argsObj.system || ''));
        var bios = {};
        var groups = (resolve.bios && resolve.bios.groups) || [];
        for (var i = 0; i < groups.length; i++) {
            var g = groups[i];
            if (!g || !g.id) continue;
            var v = scope === 'game' ? g.gameValue : (scope === 'platform' ? g.platformValue : g.systemValue);
            bios[g.id] = v || '';
        }
        return { core: core, fullscreen: fs, extraArgs: args, bios: bios };
    }

    function ensureResolve(force) {
        var target = currentTarget();
        if (!target) {
            S._resolve = null; S._resolveKey = null; S._resolveError = null; S._resolveLoading = false;
            renderPanel(null);
            return;
        }
        var key = resolveKeyOf(target);
        if (!force && key === S._resolveKey && (S._resolve || S._resolveLoading)) return;
        S._resolveKey = key;
        S._resolve = null;
        S._resolveError = null;
        S._resolveLoading = true;
        renderPanel(null);
        var q = 'systemKey=' + encodeURIComponent(target.systemKey);
        if (target.platformId) q += '&platformId=' + encodeURIComponent(target.platformId);
        if (target.gameId) q += '&gameId=' + encodeURIComponent(target.gameId);
        fetchJSON('/api/resolve?' + q).then(function (data) {
            if (S._resolveKey !== key) return;
            S._resolveLoading = false;
            S._resolveError = null;
            S._resolve = data;
            S._draft = draftFromResolve(data, S._scope);
            S._dirty = false;
            renderPanel(null);
        }).catch(function (e) {
            if (S._resolveKey !== key) return;
            S._resolveLoading = false;
            S._resolveError = (e && e.message) ? e.message : String(e);
            renderPanel(null);
        });
    }

    function emptyTargetHint() {
        if (S._scope === 'system') return T('bs_inherit_pick_system');
        if (S._scope === 'platform') return T('bs_inherit_pick_platform');
        return T('bs_inherit_pick_game');
    }

    function renderPanel(preferSel) {
        var panel = document.getElementById('bsInheritPanel');
        if (!panel) return;
        if (!currentTarget()) {
            panel.innerHTML = '<div class="bs-set-hint">' + E(emptyTargetHint()) + '</div>';
            return;
        }
        if (S._resolveLoading && !S._resolve) {
            panel.innerHTML = '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
            return;
        }
        if (S._resolveError) {
            panel.innerHTML = '<div class="bs-error">' + E(S._resolveError) + '</div>';
            return;
        }
        if (!S._resolve || !S._draft) {
            panel.innerHTML = '';
            return;
        }
        panel.innerHTML = editorHtml(S._resolve, S._draft, S._scope);
        if (preferSel && global.BSNav) global.BSNav.refresh({ prefer: preferSel });
    }

    /* ---------- 编辑器 HTML（继承标签页与游戏配置覆盖层共用） ---------- */

    function sourceLabel(src) {
        switch (src) {
            case 'game': return T('bs_source_game');
            case 'platform': return T('bs_source_platform');
            case 'system': return T('bs_source_system');
            case 'recommended':
            case 'default': return T('bs_source_default');
            case 'provider': return T('bs_source_provider');
            default: return T('bs_source_none');
        }
    }

    function chipHtml(action, attrs, active, labelHtml, title) {
        var html = '<button type="button" class="bs-chip' + (active ? ' bs-chip-active' : '') +
            '" data-focusable data-action="' + E(action) + '"';
        var keys = Object.keys(attrs || {});
        for (var i = 0; i < keys.length; i++) {
            html += ' data-' + keys[i] + '="' + E(attrs[keys[i]]) + '"';
        }
        if (title) html += ' title="' + E(title) + '"';
        return html + '>' + labelHtml + '</button>';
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

    function coreRow(resolve, draft, scope) {
        var core = resolve.core || {};
        var cands = core.candidates || [];
        var recommended = null;
        for (var i = 0; i < cands.length; i++) {
            if (cands[i] && cands[i].recommended) { recommended = cands[i]; break; }
        }
        var effText = core.effective ? coreDisplayName(cands, core.effective) : T('bs_core_missing');
        var html = '<div class="bs-inherit-row"><div class="bs-inherit-row-head">';
        html += '<span class="bs-inherit-row-title">' + E(T('bs_core')) + '</span>';
        html += '<span class="bs-source-tag">' + E(sourceLabel(core.source)) + '</span>';
        html += '<span class="bs-effective">' + E(T('bs_effective')) + ': ' + E(effText) + '</span>';
        html += '</div><div class="bs-chips">';
        var autoBase = scope === 'system' ? T('bs_core_auto') : T('bs_core_inherit');
        var autoLabel = autoBase + (recommended ? ' · ' + coreShortName(recommended) : '');
        html += chipHtml('edit-core', { core: '' }, !draft.core, E(autoLabel));
        var hasDraft = false;
        for (var j = 0; j < cands.length; j++) {
            var c = cands[j];
            if (!c || !c.coreId) continue;
            var cid = c.coreId;
            var label = coreShortName(c);
            if (c.recommended) label = '★ ' + label;
            if (eqi(cid, draft.core)) hasDraft = true;
            html += chipHtml('edit-core', { core: cid }, eqi(cid, draft.core), E(label),
                cid + (c.displayName ? ' · ' + c.displayName : ''));
        }
        if (draft.core && !hasDraft) {
            html += chipHtml('edit-core', { core: draft.core }, true, E(draft.core), draft.core);
        }
        html += '</div>';
        var warnings = core.warnings || [];
        if (warnings.length) {
            html += '<span class="bs-effective">' + E(warnings.join(' · ')) + '</span>';
        }
        return html + '</div>';
    }

    function fullscreenRow(resolve, draft) {
        var fs = resolve.fullscreen || {};
        var eff = fs.effective === false ? T('bs_fullscreen_off') : T('bs_fullscreen_on');
        var html = '<div class="bs-inherit-row"><div class="bs-inherit-row-head">';
        html += '<span class="bs-inherit-row-title">' + E(T('bs_fullscreen')) + '</span>';
        html += '<span class="bs-source-tag">' + E(sourceLabel(fs.source)) + '</span>';
        html += '<span class="bs-effective">' + E(T('bs_effective')) + ': ' + E(eff) + '</span>';
        html += '</div><div class="bs-chips">';
        html += chipHtml('edit-fullscreen', { value: '' }, draft.fullscreen === null || draft.fullscreen === undefined, E(T('bs_fullscreen_inherit')));
        html += chipHtml('edit-fullscreen', { value: 'true' }, draft.fullscreen === true, E(T('bs_fullscreen_on')));
        html += chipHtml('edit-fullscreen', { value: 'false' }, draft.fullscreen === false, E(T('bs_fullscreen_off')));
        return html + '</div></div>';
    }

    function extraArgsRow(resolve, draft) {
        var ex = resolve.extraArgs || {};
        var eff = ex.effective || '';
        var html = '<div class="bs-inherit-row"><div class="bs-inherit-row-head">';
        html += '<span class="bs-inherit-row-title">' + E(T('bs_extra_args')) + '</span>';
        html += '<span class="bs-source-tag">' + E(sourceLabel(ex.source)) + '</span>';
        if (eff) html += '<span class="bs-effective">' + E(T('bs_effective')) + ': ' + E(eff) + '</span>';
        html += '</div>';
        html += '<input class="bs-input" type="text" data-focusable data-edit="extra-args" placeholder="' +
            E(T('bs_extra_args_placeholder')) + '" value="' + E(draft.extraArgs || '') + '">';
        return html + '</div>';
    }

    function biosAvailSet(resolve) {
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

    function biosAvailState(name, avail) {
        var a = name ? (avail || {})[String(name).trim().toLowerCase()] : null;
        if (!a) return 'missing';
        if (a.local && a.server) return 'both';
        return a.local ? 'local' : 'server';
    }

    function biosAvailLabel(state) {
        switch (state) {
            case 'local': return T('bios_src_local');
            case 'server': return T('bios_src_server');
            case 'both': return T('bios_src_both');
            default: return T('bios_src_missing');
        }
    }

    function availTag(name, avail) {
        if (!name) return '';
        var st = biosAvailState(name, avail);
        var cls = st === 'missing' ? 'bs-bios-item-missing'
            : (st === 'local' ? 'bs-bios-item-avail' : 'bs-bios-item-server');
        return '<span class="' + cls + '">' + E(biosAvailLabel(st)) + '</span>';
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
        var type = String(g.type || 'one').toLowerCase();
        if (type === 'one') return g.defaultFile || '';
        if (type === 'profile') {
            var p = findProfile(g, g.defaultProfile);
            if (p) return p.title || p.id || g.defaultProfile || '';
            return g.defaultProfile || '';
        }
        return '';
    }

    function biosItemsHtml(list, avail) {
        if (!list || !list.length) return '';
        var out = '';
        for (var i = 0; i < list.length; i++) {
            var f = list[i];
            if (!f) continue;
            out += '<span class="bs-bios-file">' + E(f) + ' ' + availTag(f, avail) + '</span>';
        }
        return out;
    }

    function effectiveBiosText(g, avail) {
        var eff = g.effective || '';
        var type = String(g.type || 'one').toLowerCase();
        if (type === 'profile') {
            var pid = eff || g.defaultProfile || '';
            var prof = findProfile(g, pid);
            if (prof) {
                var items = (prof.items || []).concat(prof.optionalItems || []);
                return E(prof.title || prof.id) + (items.length ? ' — ' + biosItemsHtml(items, avail) : '');
            }
            return pid ? E(pid) : E(T('bs_bios_default'));
        }
        if (type === 'one') {
            if (eff) return E(eff) + ' ' + availTag(eff, avail);
            if (g.defaultFile) return E(T('bs_bios_default')) + ' · ' + E(g.defaultFile) + ' ' + availTag(g.defaultFile, avail);
            return E(T('bs_bios_default'));
        }
        if (type === 'multi') {
            var list = splitCsv(eff);
            if (list.length) return biosItemsHtml(list, avail);
            return E(T('bs_bios_default'));
        }
        if (type === 'all') {
            return biosItemsHtml(g.items || [], avail) || E(T('bs_bios_default'));
        }
        return eff ? E(eff) : E(T('bs_bios_default'));
    }

    function biosGroupRow(g, draft, avail) {
        var type = String(g.type || 'one').toLowerCase();
        var dv = (draft.bios && draft.bios[g.id] != null) ? String(draft.bios[g.id]) : '';
        var html = '<div class="bs-inherit-row"><div class="bs-inherit-row-head">';
        html += '<span class="bs-inherit-row-title">' + E(T('bs_bios')) + ' · ' + E(g.title || g.id) + '</span>';
        html += g.required
            ? '<span class="bs-tag bs-tag-accent">' + E(T('bs_bios_required')) + '</span>'
            : '<span class="bs-tag">' + E(T('bs_bios_optional')) + '</span>';
        html += '<span class="bs-source-tag">' + E(sourceLabel(g.source)) + '</span>';
        html += '<span class="bs-effective">' + E(T('bs_effective')) + ': ' + effectiveBiosText(g, avail) + '</span>';
        html += '</div><div class="bs-chips">';
        var multi = type === 'multi';
        var dvList = multi ? splitCsv(dv) : [];
        var inheritActive = multi ? dvList.length === 0 : !dv;
        var defaultText = defaultBiosLabel(g);
        if (type !== 'all') {
            html += chipHtml('edit-bios', { group: g.id, value: '' }, inheritActive,
                E(T('bs_bios_inherit') + (defaultText ? ' · ' + defaultText : '')));
        }
        if (type === 'one' || multi) {
            var opts = mergeUnique(g.items || [], multi ? (g.optionalItems || []) : []);
            var inList = false;
            for (var i = 0; i < opts.length; i++) {
                var item = opts[i];
                var active = multi ? listHas(dvList, item) : eqi(dv, item);
                if (!multi && active) inList = true;
                html += chipHtml('edit-bios', { group: g.id, value: item }, active, E(item) + ' ' + availTag(item, avail));
            }
            if (!multi && dv && !inList && !optContained(opts, dv)) {
                html += chipHtml('edit-bios', { group: g.id, value: dv }, true, E(dv) + ' ' + availTag(dv, avail));
            }
        } else if (type === 'profile') {
            var profiles = g.profiles || [];
            for (var j = 0; j < profiles.length; j++) {
                var p = profiles[j];
                if (!p || !p.id) continue;
                html += chipHtml('edit-bios', { group: g.id, value: p.id }, eqi(dv, p.id), E(p.title || p.id), p.id);
            }
        } else if (type === 'all') {
            var allItems = g.items || [];
            for (var k = 0; k < allItems.length; k++) {
                html += '<span class="bs-chip bs-chip-static">' + E(allItems[k]) + ' ' + availTag(allItems[k], avail) + '</span>';
            }
        }
        html += '</div>';
        if (g.allowCustom && type !== 'all') {
            html += '<input class="bs-input" type="text" data-focusable data-bios-custom="' + E(g.id) +
                '" placeholder="' + E(T('bs_bios_custom_placeholder')) + '" value="' + E(dv) + '">';
        }
        return html + '</div>';
    }

    function editorHtml(resolve, draft, scope) {
        if (!resolve || !draft) return '';
        var html = '';
        html += coreRow(resolve, draft, scope);
        html += fullscreenRow(resolve, draft);
        html += extraArgsRow(resolve, draft);
        var groups = (resolve.bios && resolve.bios.groups) || [];
        if (groups.length) {
            var avail = biosAvailSet(resolve);
            for (var i = 0; i < groups.length; i++) {
                if (groups[i]) html += biosGroupRow(groups[i], draft, avail);
            }
        } else {
            html += '<div class="bs-inherit-row"><div class="bs-inherit-row-head">' +
                '<span class="bs-inherit-row-title">' + E(T('bs_bios')) + '</span>' +
                '<span class="bs-set-hint">' + E(T('bs_bios_no_groups')) + '</span></div></div>';
        }
        return html;
    }

    /* ---------- 编辑动作 ---------- */

    function activeEditor() {
        if (S._configOpen && S._gameConfig) {
            var gc = S._gameConfig;
            return {
                scope: 'game',
                root: '#bsConfigBody',
                resolve: gc.resolve,
                draft: gc.draft,
                rerender: function (preferSel) { renderConfigBody(preferSel); }
            };
        }
        return {
            scope: S._scope,
            root: '#bsInheritPanel',
            resolve: S._resolve,
            draft: S._draft,
            rerender: function (preferSel) { renderPanel(preferSel); }
        };
    }

    function findGroup(resolve, id) {
        var groups = (resolve && resolve.bios && resolve.bios.groups) || [];
        for (var i = 0; i < groups.length; i++) {
            if (groups[i] && groups[i].id === id) return groups[i];
        }
        return null;
    }

    function onEditCore(el) {
        var ed = activeEditor();
        if (!ed || !ed.draft) return;
        var core = el.getAttribute('data-core') || '';
        var next = (core && eqi(ed.draft.core, core)) ? '' : core;
        ed.draft.core = next;
        S._dirty = true;
        sound('click');
        ed.rerender(ed.root + ' [data-action="edit-core"][data-core="' + cssAttr(next) + '"]');
    }

    function onEditFullscreen(el) {
        var ed = activeEditor();
        if (!ed || !ed.draft) return;
        var v = el.getAttribute('data-value') || '';
        ed.draft.fullscreen = v === 'true' ? true : (v === 'false' ? false : null);
        S._dirty = true;
        sound('click');
        ed.rerender(ed.root + ' [data-action="edit-fullscreen"][data-value="' + cssAttr(v) + '"]');
    }

    function onEditBios(el) {
        var ed = activeEditor();
        if (!ed || !ed.draft) return;
        var groupId = el.getAttribute('data-group') || '';
        var value = el.getAttribute('data-value') || '';
        var g = findGroup(ed.resolve, groupId);
        if (!g) return;
        var type = String(g.type || 'one').toLowerCase();
        ed.draft.bios = ed.draft.bios || {};
        var cur = ed.draft.bios[groupId] || '';
        if (type === 'multi') {
            var list = splitCsv(cur);
            var idx = -1;
            for (var i = 0; i < list.length; i++) {
                if (eqi(list[i], value)) { idx = i; break; }
            }
            if (idx >= 0) list.splice(idx, 1);
            else if (value) list.push(value);
            ed.draft.bios[groupId] = list.join(',');
        } else {
            ed.draft.bios[groupId] = (!value || eqi(cur, value)) ? '' : value;
        }
        S._dirty = true;
        sound('click');
        ed.rerender(ed.root + ' [data-action="edit-bios"][data-group="' + cssAttr(groupId) +
            '"][data-value="' + cssAttr(value) + '"]');
    }

    function onPick(el) {
        var kind = el.getAttribute('data-kind') || '';
        if (kind === 'system') {
            var key = el.getAttribute('data-key') || '';
            if (key === S._systemKey) return;
            S._systemKey = key;
            markTargetActive('system', function (c) { return c.getAttribute('data-key') === key; });
            S._dirty = false;
            sound('click');
            ensureResolve(true);
        } else if (kind === 'platform') {
            var id = el.getAttribute('data-id') || '';
            var sk = el.getAttribute('data-system-key') || '';
            if (id === S._platformId && sk === S._platformSystemKey) return;
            S._platformId = id;
            S._platformSystemKey = sk;
            markTargetActive('platform', function (c) { return c.getAttribute('data-id') === id; });
            S._dirty = false;
            sound('click');
            ensureResolve(true);
        } else if (kind === 'game-platform') {
            var pid = el.getAttribute('data-id') || '';
            if (pid === S._pickerPlatformId) return;
            S._pickerPlatformId = pid;
            S._gameId = ''; S._gameSystemKey = ''; S._gamePlatformId = ''; S._gameName = '';
            S._pickerGames = null; S._pickerError = null; S._pickerTotal = null;
            S._dirty = false;
            sound('click');
            renderInherit(selectorIn('#bsSettingsBody', 'inherit-pick', 'data-kind', 'game-platform').replace(/\]$/, '][data-id="' + cssAttr(pid) + '"]'));
        } else if (kind === 'game') {
            var gid = el.getAttribute('data-id') || '';
            var gsk = el.getAttribute('data-system-key') || '';
            var gpid = el.getAttribute('data-platform-id') || S._pickerPlatformId || '';
            if (!gsk) {
                var p = findPlatformById(gpid);
                gsk = p ? (p.systemKey || '') : '';
            }
            S._gameId = gid;
            S._gameSystemKey = gsk;
            S._gamePlatformId = gpid;
            S._gameName = el.getAttribute('data-name') || '';
            markTargetActive('game', function (c) { return c.getAttribute('data-id') === gid; });
            S._dirty = false;
            sound('click');
            ensureResolve(true);
        }
    }

    function markTargetActive(kind, predicate) {
        var nodes = document.querySelectorAll('#bsSettingsBody [data-action="inherit-pick"][data-kind="' + kind + '"]');
        for (var i = 0; i < nodes.length; i++) {
            if (predicate(nodes[i])) nodes[i].classList.add('bs-chip-active');
            else nodes[i].classList.remove('bs-chip-active');
        }
    }

    function setScope(scope) {
        if (scope !== 'system' && scope !== 'platform' && scope !== 'game') return;
        if (S._scope === scope) return;
        S._scope = scope;
        S._dirty = false;
        S._resolve = null;
        S._resolveKey = null;
        S._resolveError = null;
        S._resolveLoading = false;
        sound('click');
        renderInherit(selectorIn('#bsSettingsBody', 'inherit-scope', 'data-scope', scope));
    }

    /* ---------- 保存 / 清除 ---------- */

    function activeEditorContext() {
        if (S._configOpen && S._gameConfig) return { scope: 'game', gameConfig: S._gameConfig };
        return { scope: S._scope };
    }

    function layerRef(scope) {
        if (scope === 'system') return S._systemKey ? { root: 'systems', key: S._systemKey } : null;
        if (scope === 'platform') {
            return S._platformId ? { root: 'platforms', key: String(S._platformId) } : null;
        }
        if (scope === 'game') {
            var gid = (S._configOpen && S._gameConfig) ? S._gameConfig.gameId : S._gameId;
            return gid ? { root: 'games', key: String(gid) } : null;
        }
        return null;
    }

    function applyDraftToLayer(existing, draft) {
        var layer = (existing && typeof existing === 'object') ? existing : {};
        var core = String((draft && draft.core) || '').trim();
        if (core) layer.core = core; else delete layer.core;
        if (draft && (draft.fullscreen === true || draft.fullscreen === false)) layer.fullscreen = draft.fullscreen;
        else delete layer.fullscreen;
        var args = String((draft && draft.extraArgs) || '').trim();
        if (args) layer.extraArgs = args; else delete layer.extraArgs;
        var bios = {};
        var draftBios = (draft && draft.bios) || {};
        var keys = Object.keys(draftBios);
        for (var i = 0; i < keys.length; i++) {
            var k = keys[i];
            var v = String(draftBios[k] == null ? '' : draftBios[k]).trim();
            if (k && v) bios[k] = v;
        }
        if (Object.keys(bios).length) layer.bios = bios; else delete layer.bios;
        return layer;
    }

    function loadProfileFresh() {
        return fetchJSON('/api/profile').then(function (data) {
            S._profile = data;
            return data;
        });
    }

    function saveActive() {
        if (saving) return;
        var ctx = activeEditorContext();
        var ed = activeEditor();
        var ref = layerRef(ctx.scope);
        if (!ed || !ed.draft || !ref) return;
        saving = true;
        loadProfileFresh().then(function (pdata) {
            var profile = (pdata && pdata.profile) || {};
            var root = profile[ref.root];
            var layer = applyDraftToLayer(root ? root[ref.key] : null, ed.draft);
            if (Object.keys(layer).length === 0) {
                if (root) delete root[ref.key];
            } else {
                if (!root || typeof root !== 'object') {
                    root = {};
                    profile[ref.root] = root;
                }
                root[ref.key] = layer;
            }
            return fetchJSON('/api/profile', { method: 'PUT', body: { profile: profile } });
        }).then(function (res) {
            saving = false;
            S._profile = res;
            S._dirty = false;
            sound('toggle');
            toast(T('bs_inherit_saved'), 'success');
            updateCoverageDom();
            if (ctx.scope === 'game' && S._configOpen && S._gameConfig) {
                loadGameConfigResolve(S._gameConfig);
            } else {
                ensureResolve(true);
            }
        }).catch(function (e) {
            saving = false;
            sound('error');
            toast(T('bs_inherit_save_failed') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    function resetActive() {
        if (saving) return;
        var ctx = activeEditorContext();
        var ref = layerRef(ctx.scope);
        if (!ref) return;
        saving = true;
        loadProfileFresh().then(function (pdata) {
            var profile = (pdata && pdata.profile) || {};
            var root = profile[ref.root];
            var removed = false;
            if (root && typeof root === 'object' && Object.prototype.hasOwnProperty.call(root, ref.key)) {
                delete root[ref.key];
                removed = true;
            }
            if (!removed) return null;
            return fetchJSON('/api/profile', { method: 'PUT', body: { profile: profile } });
        }).then(function (res) {
            saving = false;
            if (res) {
                S._profile = res;
                sound('toggle');
                toast(T('bs_inherit_saved'), 'success');
                updateCoverageDom();
            }
            S._dirty = false;
            if (ctx.scope === 'game' && S._configOpen && S._gameConfig) {
                loadGameConfigResolve(S._gameConfig);
            } else {
                ensureResolve(true);
            }
        }).catch(function (e) {
            saving = false;
            sound('error');
            toast(T('bs_inherit_save_failed') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    function updateCoverageDom() {
        var el = document.getElementById('bsInheritCoverage');
        if (!el) return;
        var cov = (S._profile && S._profile.coverage) || {};
        el.textContent = T('bs_profile_coverage', {
            systems: cov.systems || 0, platforms: cov.platforms || 0, games: cov.games || 0
        });
    }

    /* ---------- 配置导入 / 导出 ---------- */

    function exportProfile() {
        fetchJSON('/api/profile').then(function (data) {
            S._profile = data;
            updateCoverageDom();
            var json = JSON.stringify((data && data.profile) ? data.profile : {}, null, 2);
            try {
                var blob = new Blob([json], { type: 'application/json' });
                var url = URL.createObjectURL(blob);
                var a = document.createElement('a');
                a.href = url;
                a.download = 'launch-profile.json';
                document.body.appendChild(a);
                a.click();
                global.setTimeout(function () {
                    try { document.body.removeChild(a); URL.revokeObjectURL(url); } catch (e) { /* ignore */ }
                }, 1000);
            } catch (e) { /* ignore */ }
            try {
                if (global.navigator && global.navigator.clipboard && global.navigator.clipboard.writeText) {
                    var pr = global.navigator.clipboard.writeText(json);
                    if (pr && typeof pr.catch === 'function') pr.catch(function () { /* ignore */ });
                }
            } catch (e) { /* ignore */ }
            sound('toggle');
            toast(T('bs_profile_exported'), 'success');
        }).catch(function (e) {
            sound('error');
            toast(T('bs_error_generic') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    function triggerFileImport() {
        var input = document.getElementById('bsProfileImportFile');
        if (input) {
            try { input.click(); } catch (e) { /* ignore */ }
        }
    }

    function importProfileText(text) {
        var parsed;
        try {
            parsed = JSON.parse(text);
        } catch (e) {
            sound('error');
            toast(T('bs_profile_invalid') + ': ' + e.message, 'error', 3600);
            return;
        }
        if (parsed && typeof parsed === 'object' && !Array.isArray(parsed) &&
            parsed.profile && typeof parsed.profile === 'object') {
            parsed = parsed.profile;
        }
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
            sound('error');
            toast(T('bs_profile_invalid'), 'error');
            return;
        }
        fetchJSON('/api/profile', { method: 'PUT', body: { profile: parsed } }).then(function (res) {
            S._profile = res;
            S._showPaste = false;
            S._dirty = false;
            sound('toggle');
            toast(T('bs_profile_imported'), 'success');
            if (S.tab === 'inherit') {
                renderInherit();
                ensureResolve(true);
            }
        }).catch(function (e) {
            sound('error');
            toast(T('bs_profile_invalid') + ((e && e.message) ? ': ' + e.message : ''), 'error', 3600);
        });
    }

    function togglePaste() {
        S._showPaste = !S._showPaste;
        var area = document.getElementById('bsPasteArea');
        if (area) area.classList.toggle('hidden', !S._showPaste);
        if (S._showPaste) {
            var ta = document.getElementById('bsProfilePaste');
            if (ta) {
                ta.value = '';
                if (global.BSNav) global.BSNav.refresh({ prefer: '#bsProfilePaste' });
                try { ta.focus(); } catch (e) { /* ignore */ }
            }
        }
    }

    function closePaste() {
        S._showPaste = false;
        var area = document.getElementById('bsPasteArea');
        if (area) area.classList.add('hidden');
        if (global.BSNav) global.BSNav.refresh({ prefer: selectorIn('#bsSettingsBody', 'profile-paste') });
    }

    function confirmPaste() {
        var ta = document.getElementById('bsProfilePaste');
        var text = ta ? String(ta.value || '').trim() : '';
        if (!text) {
            toast(T('bs_profile_invalid'), 'warning');
            return;
        }
        importProfileText(text);
    }

    /* ==================== 游戏级配置覆盖层 ==================== */

    function openGameConfig(game) {
        if (!game) return;
        var gc = {
            gameId: String(game.id),
            name: game.name || '',
            systemKey: game.systemKey || '',
            platformId: (game.platformId != null) ? String(game.platformId) : '',
            loading: true,
            error: null,
            resolve: null,
            draft: null
        };
        S._gameConfig = gc;
        S._configOpen = true;
        S._gcSeq++;
        var title = document.getElementById('bsConfigTitle');
        if (title) title.textContent = T('bs_game_config_title') + (gc.name ? ' — ' + gc.name : '');
        var body = document.getElementById('bsConfigBody');
        if (body) body.innerHTML = '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
        if (global.BS && typeof global.BS.openOverlay === 'function') global.BS.openOverlay('config');
        if (!gc.systemKey) {
            gc.loading = false;
            gc.error = T('bs_unsupported_system');
            renderConfigBody();
            return;
        }
        loadGameConfigResolve(gc);
    }

    function closeGameConfig() {
        S._configOpen = false;
        S._gameConfig = null;
        S._gcSeq++;
    }

    function loadGameConfigResolve(gc) {
        if (!gc) return Promise.resolve();
        gc.loading = true;
        gc.error = null;
        renderConfigBody();
        var seq = ++S._gcSeq;
        var q = 'systemKey=' + encodeURIComponent(gc.systemKey || '') + '&gameId=' + encodeURIComponent(gc.gameId);
        if (gc.platformId) q += '&platformId=' + encodeURIComponent(gc.platformId);
        return fetchJSON('/api/resolve?' + q).then(function (data) {
            if (seq !== S._gcSeq || S._gameConfig !== gc) return;
            gc.loading = false;
            gc.resolve = data;
            gc.draft = draftFromResolve(data, 'game');
            renderConfigBody();
        }).catch(function (e) {
            if (seq !== S._gcSeq || S._gameConfig !== gc) return;
            gc.loading = false;
            gc.error = (e && e.message) ? e.message : String(e);
            renderConfigBody();
        });
    }

    function renderConfigBody(preferSel) {
        var body = document.getElementById('bsConfigBody');
        if (!body) return;
        var gc = S._gameConfig;
        if (!gc) {
            body.innerHTML = '';
            return;
        }
        if (gc.loading) {
            body.innerHTML = '<div class="bs-loading">' + E(T('bs_loading')) + '</div>';
        } else if (gc.error) {
            body.innerHTML = '<div class="bs-error">' + E(gc.error) + '</div>';
        } else {
            var html = '<div class="bs-set-hint">' + E(T('bs_game_config_hint')) + '</div>';
            html += '<div class="bs-inherit-panel">' + editorHtml(gc.resolve, gc.draft, 'game') + '</div>';
            html += '<div class="bs-inherit-foot">';
            html += '<span class="bs-inherit-subhint">' + E(gc.name || '') + '</span>';
            html += '<div class="bs-inherit-actions">';
            html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="game-config-reset">' + E(T('bs_inherit_reset')) + '</button>';
            html += '<button type="button" class="bs-btn bs-btn-small bs-btn-primary" data-focusable data-action="game-config-save">' + E(T('bs_inherit_save')) + '</button>';
            html += '</div></div>';
            body.innerHTML = html;
        }
        if (global.BSNav) {
            global.BSNav.refresh({ prefer: preferSel || '#bsConfigBody [data-action="edit-core"]' });
        }
    }

    /* ==================== 关于标签页 ==================== */

    function aboutItem(key, valHtml) {
        return '<div class="bs-about-item"><span class="bs-about-key">' + E(key) + '</span>' +
            '<span class="bs-about-val">' + valHtml + '</span></div>';
    }

    function renderAbout(container) {
        var st = (global.BS && global.BS.state) || {};
        var fk = st.fk || {};
        var ra = st.retroArch || {};
        var connected = !!fk.connected;
        var fkText = connected
            ? T('bs_about_fk_connected', { version: fk.serverVersion || '?' })
            : T('bs_about_fk_disconnected');
        var raHtml;
        if (ra.found) {
            raHtml = E(ra.executable || '') + '<br>' + E(T('bs_about_cores')) + ': ' +
                E(String(ra.installedCoreCount != null ? ra.installedCoreCount : 0)) + ' / ' +
                E(String(ra.coreCount != null ? ra.coreCount : 0));
        } else {
            raHtml = E(T('bs_about_retroarch_missing'));
        }
        var lang = (global.I18n && global.I18n.getCurrentLanguage) ? global.I18n.getCurrentLanguage() : 'zh-CN';
        var langLabel = (global.I18n && global.I18n.languageLabel) ? global.I18n.languageLabel(lang) : lang;
        var html = '<div class="bs-set-section">';
        html += '<div class="bs-about-grid">';
        html += aboutItem(T('bs_about_title'), E(T('bs_about_version', { version: st.version || '?' })));
        html += aboutItem(T('bs_about_fk'), E(fkText));
        html += aboutItem(T('bs_about_retroarch'), raHtml);
        html += aboutItem(T('bs_about_language'), E(langLabel));
        html += '</div>';
        html += '<div class="bs-set-row"><div class="bs-setting-item"><span class="bs-setting-label">' + E(T('bs_settings_title')) + '</span></div>';
        html += '<div class="bs-setting-actions">';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="lang">' + E(T('bs_switch_language')) + ': ' + E(langLabel) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="toggle-fullscreen">' + E(T('bs_toggle_fullscreen')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small" data-focusable data-action="app-refresh">' + E(T('bs_app_refresh')) + '</button>';
        html += '<button type="button" class="bs-btn bs-btn-small bs-btn-danger" data-focusable data-action="exit-bigscreen">' + E(T('bs_exit_bigscreen')) + '</button>';
        html += '</div></div></div>';
        container.innerHTML = html;
    }

    /* ==================== 事件入口 ==================== */

    function handleActivate(el, action) {
        switch (action) {
            case 'theme-apply':
                applyTheme(el.getAttribute('data-theme-id') || '');
                return true;
            case 'theme-refresh':
                refreshThemes();
                return true;
            case 'platforms-reload':
                if (!el.closest || !el.closest('#bsSettingsBody')) return false;
                reloadPlatformsTab();
                return true;
            case 'platform-toggle':
                togglePlatform(el.getAttribute('data-system-key') || '', el.getAttribute('data-platform-id'));
                return true;
            case 'platforms-all':
                enableAllPlatforms();
                return true;
            case 'inherit-scope':
                setScope(el.getAttribute('data-scope') || '');
                return true;
            case 'inherit-pick':
                onPick(el);
                return true;
            case 'inherit-save':
            case 'game-config-save':
                saveActive();
                return true;
            case 'inherit-reset':
            case 'game-config-reset':
                resetActive();
                return true;
            case 'edit-core':
                onEditCore(el);
                return true;
            case 'edit-fullscreen':
                onEditFullscreen(el);
                return true;
            case 'edit-bios':
                onEditBios(el);
                return true;
            case 'profile-export':
                exportProfile();
                return true;
            case 'profile-import':
                triggerFileImport();
                return true;
            case 'profile-paste':
                togglePaste();
                return true;
            case 'profile-paste-confirm':
                confirmPaste();
                return true;
            case 'profile-paste-cancel':
                closePaste();
                return true;
            default:
                return false;
        }
    }

    function handleInput(target) {
        if (!target || !target.getAttribute) return;
        if (target.id === 'bsGameSearch') {
            onGameSearchInput(target.value);
            return;
        }
        var edit = target.getAttribute('data-edit');
        if (edit === 'extra-args') {
            var ed = activeEditor();
            if (ed && ed.draft) {
                ed.draft.extraArgs = target.value;
                S._dirty = true;
            }
            return;
        }
        var groupId = target.getAttribute('data-bios-custom');
        if (groupId) {
            var ed2 = activeEditor();
            if (ed2 && ed2.draft) {
                ed2.draft.bios = ed2.draft.bios || {};
                ed2.draft.bios[groupId] = target.value;
                S._dirty = true;
            }
        }
    }

    function handleChange(target) {
        if (!target || !target.getAttribute) return;
        if (target.id === 'bsProfileImportFile') {
            var file = target.files && target.files[0];
            if (file && global.FileReader) {
                var reader = new global.FileReader();
                reader.onload = function () { importProfileText(String(reader.result || '')); };
                reader.readAsText(file);
            }
            try { target.value = ''; } catch (e) { /* ignore */ }
            return;
        }
        if (target.getAttribute('data-bios-custom')) {
            var ed = activeEditor();
            if (ed && ed.draft) {
                S._dirty = true;
                ed.rerender(ed.root + ' [data-action="edit-core"]');
            }
        }
    }

    function onConfigEvent(cfg, prev) {
        prev = prev || {};
        cfg = cfg || {};
        var themeChanged = String(prev.theme || '') !== String(cfg.theme || '');
        var systemsChanged = String(prev.systemsRaw || '') !== String(cfg.systemsRaw || '');
        if (!themeChanged && !systemsChanged) return;
        if (S.tab === 'theme' && themeChanged) {
            rerenderSettings(selectorIn('#bsSettingsBody', 'theme-apply', 'data-theme-id', cfg.theme || ''));
        } else if (S.tab === 'platforms' && systemsChanged) {
            if (S._platforms) syncPlatformsEnabled(cfg);
            rerenderSettings();
        }
    }

    function onProfileEvent(data) {
        if (!data) return;
        S._profile = data;
        updateCoverageDom();
    }

    global.BSSettings = {
        render: render,
        handleActivate: handleActivate,
        handleInput: handleInput,
        handleChange: handleChange,
        onConfigEvent: onConfigEvent,
        onProfileEvent: onProfileEvent,
        openGameConfig: openGameConfig,
        closeGameConfig: closeGameConfig
    };
})(window);
