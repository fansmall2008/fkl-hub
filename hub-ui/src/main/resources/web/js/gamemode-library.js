/**
 * gamemode-library.js — 游戏模式「游戏库」视图与游戏详情/启动（window.GMLib）
 *
 * 共享状态与工具来自 gamemode.js 暴露的 window.GM；覆盖层编辑模态框来自 gamemode-scope.js（window.GMScope）。
 * 本文件只定义函数，运行时才访问 GM。
 */
(function (global) {
    'use strict';

    function gm() { return global.GM; }
    function S() { return global.GM ? global.GM.S : {}; }
    function byId(id) { return document.getElementById(id); }
    function t(k, v) { return gm().t(k, v); }
    function E(v) { return gm().esc(v); }
    function toast(m, k) { gm().toast(m, k); }
    function errMsg(e) { return gm().errMsg(e); }
    function fetchJSON(u, o) { return gm().fetchJSON(u, o); }

    /* ==================== 系统 / resolve URL ==================== */

    /** 平台的生效系统 key（平台存在时以平台为准，无平台时回退到游戏条目自带值）。 */
    function systemKeyFor(game, p) {
        if (p) return p.systemKey ? String(p.systemKey) : '';
        return (game && game.systemKey) ? String(game.systemKey) : '';
    }

    /**
     * 构造 /api/resolve URL。
     * 约定：gameId 必须是 FK 数字主键（与后端 optLong 解析一致），不是 game.gameId 字符串。
     */
    function resolveUrlForGame(game, p) {
        var sysKey = systemKeyFor(game, p);
        if (!sysKey) return '';
        var s = S();
        var url = '/api/resolve?systemKey=' + encodeURIComponent(sysKey);
        var pid = (game && game.platformId != null) ? game.platformId : s.libPlatformId;
        if (pid != null && pid !== '') url += '&platformId=' + encodeURIComponent(pid);
        if (game && game.id != null && game.id !== '') url += '&gameId=' + encodeURIComponent(game.id);
        return url;
    }

    /* ==================== 进入游戏库 ==================== */

    function openLibrary(platformId) {
        var s = S(), g = gm();
        var p = g.findPlatform(platformId);
        if (!p) { toast(t('gm_platform_missing'), 'error'); return; }
        if (!p.supported) { toast(t('bs_unsupported_system'), 'error'); return; }
        s.libPlatformId = (p.id != null) ? p.id : platformId;
        s.libPage = 1;
        s.libSearch = '';
        s.libGames = [];
        s.libTotal = 0;
        s.libTotalPages = 1;
        s.libError = null;
        s.libLoading = false;
        s.libReq = (s.libReq || 0) + 1;
        s.selectedGameId = null;
        s.selectedGame = null;
        s.selectedResolve = null;
        s.selectedVersionIdx = -1;
        s.detailLoading = false;
        s.detailError = null;
        s.detailReq = (s.detailReq || 0) + 1;
        var searchEl = byId('gmGameSearch');
        if (searchEl) searchEl.value = '';
        g.switchView('library');
    }

    function enter() {
        var s = S();
        var searchEl = byId('gmGameSearch');
        if (searchEl && searchEl.value !== (s.libSearch || '')) searchEl.value = s.libSearch || '';
        if (s.libPlatformId == null) { renderEmpty(); return; }
        var p = gm().findPlatform(s.libPlatformId);
        if (!p) {
            s.libPlatformId = null;
            s.selectedGameId = null;
            s.selectedGame = null;
            s.selectedResolve = null;
            s.selectedVersionIdx = -1;
            renderEmpty();
            return;
        }
        renderSide();
        renderDetail();
        loadGames();
    }

    function onPlatformsUpdated() {
        var s = S();
        if (s.view !== 'library') return;
        if (s.libPlatformId == null) { renderEmpty(); return; }
        if (!gm().findPlatform(s.libPlatformId)) { renderEmpty(); return; }
        renderSide();
        if (s.selectedGameId != null) refreshSelected();
    }

    /* ==================== 空态 / 侧栏 ==================== */

    function hidePager() {
        var pager = byId('gmPager');
        if (pager) pager.classList.add('gm-hidden');
    }

    function renderEmpty() {
        var side = byId('gmLibrarySide');
        if (side) {
            side.innerHTML =
                '<div class="gm-side-label">' + E(t('gm_tab_library')) + '</div>' +
                '<div class="gm-muted" style="font-size:12.5px">' + E(t('bs_select_platform_hint')) + '</div>' +
                '<button type="button" class="gm-btn gm-btn-primary gm-btn-sm" data-action="switch-tab" data-tab="platforms">' +
                    E(t('gm_tab_platforms')) +
                '</button>';
        }
        var grid = byId('gmGameGrid');
        if (grid) grid.innerHTML = '';
        var stateEl = byId('gmLibraryState');
        if (stateEl) gm().setInlineState(stateEl, t('bs_select_platform_hint'), false);
        hidePager();
        var totalEl = byId('gmGameTotal');
        if (totalEl) totalEl.textContent = '';
        var detail = byId('gmGameDetail');
        if (detail) {
            detail.innerHTML = '<div class="gm-system-empty">' +
                '<div style="font-size:34px">📚</div>' +
                '<div>' + E(t('bs_select_platform_hint')) + '</div>' +
            '</div>';
        }
    }

    function renderSide() {
        var side = byId('gmLibrarySide');
        if (!side) return;
        var s = S(), g = gm();
        var p = g.findPlatform(s.libPlatformId);
        if (!p) return;
        var name = p.name || ('#' + p.id);
        var initial = (String(name).trim().charAt(0) || '?').toUpperCase();
        var count = (p.gameCount != null ? p.gameCount : 0) + ' ' + t('bs_games_unit');
        var icon = '<div class="gm-platform-icon">' + E(initial) +
            (p.iconUrl ? '<img src="' + E(p.iconUrl) + '" alt="" loading="lazy">' : '') + '</div>';
        var hasSystem = !!p.systemKey;
        var disabled = (!hasSystem || s.platformBusy) ? ' disabled' : '';
        var layerTitle = hasSystem ? '' : ' title="' + E(t('gm_library_no_system')) + '"';
        side.innerHTML =
            '<div class="gm-library-side-top">' +
                '<button type="button" class="gm-btn gm-btn-ghost gm-btn-sm" data-action="back-platforms">' +
                    '← ' + E(t('bs_back')) +
                '</button>' +
            '</div>' +
            '<div class="gm-library-side-platform">' + icon +
                '<div>' +
                    '<div class="gm-library-side-name">' + E(name) + '</div>' +
                    '<div class="gm-muted" style="font-size:12px">' + E(count) + '</div>' +
                '</div>' +
            '</div>' +
            '<div class="gm-library-side-section">' +
                '<div class="gm-side-label">' + E(t('gm_platform_system')) + '</div>' +
                '<div class="gm-platform-system-row">' + g.systemSelectHtml(p) + '</div>' +
                '<div class="gm-platform-tags">' + g.platformSourceBadge(p) + g.platformStatusBadge(p) + '</div>' +
            '</div>' +
            '<div class="gm-library-side-section">' +
                '<button type="button" class="gm-btn gm-btn-sm" data-action="open-platform-scope" data-id="' +
                    E(p.id) + '"' + disabled + layerTitle + '>' +
                    E(t('gm_platform_layer')) +
                '</button>' +
                (hasSystem ? '' : '<div class="gm-muted" style="font-size:12px">' + E(t('gm_library_no_system')) + '</div>') +
            '</div>';
    }

    /* ==================== 游戏列表（分页 + 搜索） ==================== */

    function loadGames() {
        var s = S();
        if (s.libPlatformId == null) { renderEmpty(); return; }
        var req = (s.libReq || 0) + 1;
        s.libReq = req;
        s.libLoading = true;
        s.libError = null;
        renderGames();
        var url = '/api/games?platformId=' + encodeURIComponent(s.libPlatformId) +
            '&page=' + encodeURIComponent(s.libPage || 1) +
            '&pageSize=' + encodeURIComponent(s.libPageSize || 48);
        if (s.libSearch) url += '&search=' + encodeURIComponent(s.libSearch);
        fetchJSON(url).then(function (d) {
            if (req !== s.libReq) return;
            s.libLoading = false;
            var list = (d && Array.isArray(d.games)) ? d.games : [];
            s.libGames = list;
            s.libTotal = (d && d.total != null) ? Number(d.total) : list.length;
            var tp = (d && d.totalPages != null) ? Number(d.totalPages) : 1;
            s.libTotalPages = (tp && tp > 0) ? tp : 1;
            if (d && d.page != null) {
                var pg = Number(d.page);
                if (pg > 0) s.libPage = pg;
            }
            if (s.libPage < 1) s.libPage = 1;
            if (s.libPage > s.libTotalPages) s.libPage = s.libTotalPages;
            renderGames();
        }, function (e) {
            if (req !== s.libReq) return;
            s.libLoading = false;
            s.libGames = [];
            s.libTotal = 0;
            s.libTotalPages = 1;
            s.libError = (e && e.status === 503)
                ? t('bs_fk_disconnected')
                : (t('bs_load_failed') + ': ' + errMsg(e));
            renderGames();
        });
    }

    function renderPager() {
        var s = S();
        var pager = byId('gmPager');
        if (!pager) return;
        if (!s.libTotalPages || s.libTotalPages <= 1) { hidePager(); return; }
        pager.classList.remove('gm-hidden');
        var info = byId('gmPageInfo');
        if (info) info.textContent = t('bs_page_info', { page: s.libPage, total: s.libTotalPages });
        var btns = pager.querySelectorAll('[data-page]');
        for (var i = 0; i < btns.length; i++) {
            var which = btns[i].getAttribute('data-page');
            if (which === 'prev') btns[i].disabled = s.libPage <= 1;
            else if (which === 'next') btns[i].disabled = s.libPage >= s.libTotalPages;
        }
    }

    function gameCardHtml(item) {
        if (!item) return '';
        var s = S();
        var id = item.id;
        var name = item.name || ('#' + id);
        var initial = (String(name).trim().charAt(0) || '?').toUpperCase();
        var selected = s.selectedGameId != null && String(id) === String(s.selectedGameId);
        var cover = '<div class="gm-cover"><span class="gm-cover-fallback">' + E(initial) + '</span>' +
            (item.coverUrl ? '<img src="' + E(item.coverUrl) + '" alt="" loading="lazy">' : '') + '</div>';
        var sub = '';
        if (item.exists === false) {
            sub = '<div class="gm-game-sub gm-game-missing">' + E(t('bs_missing_file')) + '</div>';
        } else if (item.fileName) {
            sub = '<div class="gm-game-sub" title="' + E(item.fileName) + '">' + E(item.fileName) + '</div>';
        }
        return '<button type="button" class="gm-game-card' + (selected ? ' gm-game-selected' : '') +
            '" data-action="select-game" data-id="' + E(id) + '">' +
            cover +
            '<div class="gm-game-name" title="' + E(name) + '">' + E(name) + '</div>' +
            sub +
        '</button>';
    }

    function renderGames() {
        var s = S(), g = gm();
        var grid = byId('gmGameGrid');
        var stateEl = byId('gmLibraryState');
        var totalEl = byId('gmGameTotal');
        if (!grid) return;
        if (totalEl) totalEl.textContent = (s.libTotal > 0) ? t('gm_games_total', { total: s.libTotal }) : '';
        if (s.libLoading) {
            grid.innerHTML = '';
            hidePager();
            g.setInlineState(stateEl, t('bs_loading'), false, true);
            return;
        }
        if (s.libError) {
            grid.innerHTML = '';
            hidePager();
            g.setInlineState(stateEl, s.libError, true);
            return;
        }
        if (!s.libGames.length) {
            grid.innerHTML = '';
            hidePager();
            g.setInlineState(stateEl, t('bs_no_games'), false);
            return;
        }
        g.hideInlineState(stateEl);
        grid.innerHTML = s.libGames.map(gameCardHtml).join('');
        renderPager();
    }

    function setSearch(value) {
        var s = S();
        var v = (value == null) ? '' : String(value);
        if (v === (s.libSearch || '')) return;
        s.libSearch = v;
        s.libPage = 1;
        if (s.libPlatformId == null) return;
        loadGames();
    }

    function changePage(delta) {
        var s = S();
        if (s.libPlatformId == null || s.libLoading) return;
        var next = (s.libPage || 1) + (delta > 0 ? 1 : -1);
        if (next < 1 || next > (s.libTotalPages || 1)) return;
        s.libPage = next;
        loadGames();
        var grid = byId('gmGameGrid');
        if (grid && typeof grid.scrollTo === 'function') grid.scrollTo(0, 0);
    }

    /* ==================== 选中游戏与详情 ==================== */

    function highlightSelected() {
        var grid = byId('gmGameGrid');
        if (!grid) return;
        var s = S();
        var cards = grid.querySelectorAll('.gm-game-card');
        for (var i = 0; i < cards.length; i++) {
            var id = cards[i].getAttribute('data-id');
            var on = s.selectedGameId != null && String(id) === String(s.selectedGameId);
            cards[i].classList.toggle('gm-game-selected', on);
        }
    }

    function defaultVersionIndex(game) {
        var vs = (game && Array.isArray(game.versions)) ? game.versions : [];
        for (var i = 0; i < vs.length; i++) {
            if (vs[i] && vs[i].isDefault) return i;
        }
        return vs.length ? 0 : -1;
    }

    function selectGame(id) {
        var s = S(), g = gm();
        if (id == null || id === '') return;
        var key = String(id);
        if (s.selectedGameId != null && String(s.selectedGameId) === key && s.selectedGame && !s.detailError) {
            highlightSelected();
            return;
        }
        s.selectedGameId = id;
        highlightSelected();
        var req = (s.detailReq || 0) + 1;
        s.detailReq = req;
        s.detailLoading = true;
        s.detailError = null;
        s.selectedGame = null;
        s.selectedResolve = null;
        s.selectedVersionIdx = -1;
        renderDetail();
        fetchJSON('/api/games/' + encodeURIComponent(id)).then(function (d) {
            if (req !== s.detailReq) return;
            var game = (d && d.game) ? d.game : d;
            s.selectedGame = game || null;
            s.selectedVersionIdx = defaultVersionIndex(game);
            var p = g.findPlatform(s.libPlatformId);
            var url = resolveUrlForGame(game, p);
            if (!url) {
                s.detailLoading = false;
                renderDetail();
                return;
            }
            fetchJSON(url).then(function (r) {
                if (req !== s.detailReq) return;
                s.selectedResolve = r || null;
                s.detailLoading = false;
                renderDetail();
            }, function (e) {
                if (req !== s.detailReq) return;
                s.detailLoading = false;
                s.detailError = errMsg(e);
                renderDetail();
            });
        }, function (e) {
            if (req !== s.detailReq) return;
            s.detailLoading = false;
            s.detailError = errMsg(e);
            renderDetail();
        });
    }

    /** 覆盖层保存 / 平台系统变更 / SSE profile 事件后刷新当前选中游戏的 resolve（不进入 loading 态）。 */
    function refreshSelected() {
        var s = S(), g = gm();
        if (s.libPlatformId == null) return;
        var game = s.selectedGame;
        if (!game) {
            if (s.selectedGameId != null && !s.detailLoading) selectGame(s.selectedGameId);
            return;
        }
        var p = g.findPlatform(s.libPlatformId);
        var url = resolveUrlForGame(game, p);
        if (!url) {
            s.selectedResolve = null;
            s.detailError = null;
            renderDetail();
            return;
        }
        var req = (s.detailReq || 0) + 1;
        s.detailReq = req;
        fetchJSON(url).then(function (r) {
            if (req !== s.detailReq) return;
            s.selectedResolve = r || null;
            s.detailError = null;
            renderDetail();
        }, function (e) {
            if (req !== s.detailReq) return;
            s.detailError = errMsg(e);
            renderDetail();
        });
    }

    function setVersionIndex(value) {
        var n = Number(value);
        S().selectedVersionIdx = (isFinite(n) && n >= 0) ? Math.floor(n) : -1;
    }

    /* ==================== 详情面板 ==================== */

    function metaRow(label, val) {
        if (val == null) return '';
        var text = String(val).trim();
        if (!text) return '';
        return '<dt>' + E(label) + '</dt><dd>' + E(text) + '</dd>';
    }

    function actionsHtml() {
        var s = S(), g = gm();
        var game = s.selectedGame;
        if (!game) return '';
        var p = g.findPlatform(s.libPlatformId);
        var ls = s.launch || {};
        var hasSystem = !!resolveUrlForGame(game, p);
        var runningThis = !!ls.running && ls.gameId != null && String(ls.gameId) === String(game.id);
        if (runningThis && ls.canStop) {
            return '<button type="button" class="gm-btn gm-btn-danger gm-btn-lg" data-action="stop-game">' +
                E(t('bs_stop_game')) + '</button>';
        }
        var disabledReason = '';
        if (!hasSystem) disabledReason = t('gm_library_no_system');
        else if (ls.launching || ls.running) disabledReason = t('gm_play_unavailable_busy');
        else if (!(p && p.playable)) disabledReason = t('gm_play_unavailable_core');
        var playBtn = '<button type="button" class="gm-btn gm-btn-primary gm-btn-lg" data-action="launch-game"' +
            (disabledReason ? ' disabled title="' + E(disabledReason) + '"' : '') + '>' +
            E(t('bs_play')) + '</button>';
        var gameScopeBtn = '<button type="button" class="gm-btn" data-action="open-game-scope"' +
            (!hasSystem ? ' disabled title="' + E(t('gm_library_no_system')) + '"' : '') + '>' +
            E(t('gm_game_layer')) + '</button>';
        return playBtn + gameScopeBtn;
    }

    function refreshDetailActions() {
        var s = S();
        if (!s.selectedGame || s.view !== 'library') return;
        var host = byId('gmDetailActions');
        if (!host) return;
        host.innerHTML = actionsHtml();
    }

    function versionsFieldHtml(game, selectedIdx) {
        var versions = Array.isArray(game.versions) ? game.versions : [];
        if (!versions.length) return '';
        var opts = '';
        for (var i = 0; i < versions.length; i++) {
            var v = versions[i] || {};
            var fmt = v.format ? String(v.format) : '';
            var label = v.label ? String(v.label) : (fmt || ('#' + (i + 1)));
            if (v.label && fmt && String(v.label) !== fmt) label += ' (' + fmt + ')';
            if (v.exists === false) label += ' · ' + t('gm_version_missing');
            opts += '<option value="' + E(String(i)) + '"' + (i === selectedIdx ? ' selected' : '') + '>' +
                E(label) + '</option>';
        }
        return '<div class="gm-field">' +
            '<div class="gm-field-label">' + E(t('gm_versions')) + '</div>' +
            '<select class="gm-select" data-input="game-version">' + opts + '</select>' +
        '</div>';
    }

    function resolveSectionHtml(s, hasSystem) {
        var g = gm();
        if (!hasSystem) {
            return '<div class="gm-inline-state gm-inline-error">' + E(t('gm_library_no_system')) + '</div>';
        }
        if (s.detailError) {
            return '<div class="gm-inline-state gm-inline-error">' + E(s.detailError) + '</div>';
        }
        var r = s.selectedResolve;
        if (!r) return '';
        var rows = '';
        var core = r.core || {};
        rows += g.rowHtml(t('bs_core'), E(g.effectiveCoreText(r)), core.source);
        var fs = r.fullscreen || {};
        rows += g.rowHtml(t('bs_fullscreen'),
            E(fs.effective === false ? t('bs_fullscreen_off') : t('bs_fullscreen_on')), fs.source);
        var args = r.extraArgs || {};
        if (args.effective) {
            rows += g.rowHtml(t('bs_extra_args'), '<span class="gm-code">' + E(args.effective) + '</span>', args.source);
        }
        var groups = (r.bios && r.bios.groups) || [];
        var avail = g.availSet(r);
        for (var i = 0; i < groups.length; i++) {
            var b = groups[i];
            if (!b) continue;
            var title = t('bs_bios') + ' · ' + (b.title || b.id) +
                ' (' + (b.required ? t('bs_bios_required') : t('bs_bios_optional')) + ')';
            rows += g.rowHtml(title, g.effectiveBiosHtml(b, avail), b.source);
        }
        return '<div class="gm-detail-section">' +
            '<div class="gm-field-label">' + E(t('gm_viewing_effective')) + '</div>' +
            '<div class="gm-summary-list">' + rows + '</div>' +
        '</div>';
    }

    function renderDetail() {
        var host = byId('gmGameDetail');
        if (!host) return;
        var s = S(), g = gm();
        if (s.selectedGameId == null) {
            host.innerHTML = '<div class="gm-system-empty">' +
                '<div style="font-size:34px">🎮</div>' +
                '<div class="gm-muted">' + E(t('bs_select_platform_hint')) + '</div>' +
            '</div>';
            return;
        }
        if (s.detailError && !s.selectedGame) {
            host.innerHTML = '<div class="gm-inline-state gm-inline-error">' +
                E(t('bs_load_failed') + ': ' + s.detailError) +
            '</div>';
            return;
        }
        if (s.detailLoading || !s.selectedGame) {
            host.innerHTML = g.loadingHtml(t('bs_loading'));
            return;
        }
        var game = s.selectedGame;
        var p = g.findPlatform(s.libPlatformId);
        var title = game.translatedName || game.name || ('#' + game.id);
        var orig = (game.translatedName && game.name && game.translatedName !== game.name) ? game.name : '';
        var initial = (String(title).trim().charAt(0) || '?').toUpperCase();
        var cover = '<div class="gm-detail-cover gm-cover">' +
            '<span class="gm-cover-fallback">' + E(initial) + '</span>' +
            (game.coverUrl ? '<img src="' + E(game.coverUrl) + '" alt="" loading="lazy">' : '') +
        '</div>';
        var tags = '';
        var platName = game.platformName || (p && p.name) || '';
        if (platName) tags += '<span class="gm-badge">' + E(platName) + '</span>';
        var sysName = (s.selectedResolve && s.selectedResolve.systemName) || (p && p.systemName) || '';
        if (sysName) tags += '<span class="gm-badge gm-badge-accent">' + E(sysName) + '</span>';
        var meta = '';
        meta += metaRow(t('bs_genre'), game.genre);
        meta += metaRow(t('bs_developer'), game.developer);
        meta += metaRow(t('bs_publisher'), game.publisher);
        meta += metaRow(t('bs_release'), game.releaseDate);
        meta += metaRow(t('bs_players'), game.players);
        meta += metaRow(t('bs_rating'), game.rating);
        var desc = game.translatedDesc || game.desc || '';
        var hasSystem = !!resolveUrlForGame(game, p);
        host.innerHTML =
            '<div class="gm-detail-top">' + cover +
                '<div class="gm-detail-titles">' +
                    '<h2 class="gm-detail-title">' + E(title) + '</h2>' +
                    (orig ? '<div class="gm-detail-orig">' + E(orig) + '</div>' : '') +
                    (tags ? '<div class="gm-detail-tags">' + tags + '</div>' : '') +
                '</div>' +
            '</div>' +
            (meta ? '<dl class="gm-meta-grid">' + meta + '</dl>' : '') +
            (desc ? '<div class="gm-detail-desc">' + E(desc) + '</div>' : '') +
            versionsFieldHtml(game, s.selectedVersionIdx) +
            '<div id="gmDetailActions" class="gm-detail-actions">' + actionsHtml() + '</div>' +
            resolveSectionHtml(s, hasSystem);
    }

    /* ==================== 覆盖层入口（游戏层 / 平台层） ==================== */

    function openGameScope() {
        var s = S(), g = gm();
        var game = s.selectedGame;
        if (!game || !global.GMScope) return;
        var p = g.findPlatform(s.libPlatformId);
        var sysKey = systemKeyFor(game, p);
        if (!sysKey) { toast(t('gm_library_no_system'), 'error'); return; }
        var pid = (game.platformId != null) ? game.platformId : s.libPlatformId;
        global.GMScope.openEditor({
            scope: 'game',
            key: String(game.id),
            systemKey: sysKey,
            platformId: pid,
            gameId: game.id,
            title: game.translatedName || game.name || ('#' + game.id),
            sub: t('bs_layer_game') + ' · ' + (game.platformName || (p && p.name) || '')
        });
    }

    function openPlatformScope(platformId) {
        var s = S(), g = gm();
        if (!global.GMScope) return;
        var pid = (platformId != null && platformId !== '') ? platformId : s.libPlatformId;
        var p = g.findPlatform(pid);
        if (!p) { toast(t('gm_platform_missing'), 'error'); return; }
        if (!p.systemKey) { toast(t('gm_library_no_system'), 'error'); return; }
        global.GMScope.openEditor({
            scope: 'platform',
            key: String(p.id),
            systemKey: String(p.systemKey),
            platformId: p.id,
            title: p.name || ('#' + p.id),
            sub: t('bs_layer_platform') + ' · ' + (p.systemName || p.systemKey)
        });
    }

    /* ==================== 重渲染 ==================== */

    function rerenderAll() {
        var s = S();
        if (s.view !== 'library') return;
        if (s.libPlatformId == null) { renderEmpty(); return; }
        renderSide();
        renderGames();
        renderDetail();
    }

    global.GMLib = {
        enter: enter,
        openLibrary: openLibrary,
        onPlatformsUpdated: onPlatformsUpdated,
        selectGame: selectGame,
        refreshSelected: refreshSelected,
        refreshDetailActions: refreshDetailActions,
        loadGames: loadGames,
        setSearch: setSearch,
        changePage: changePage,
        setVersionIndex: setVersionIndex,
        rerenderAll: rerenderAll,
        openGameScope: openGameScope,
        openPlatformScope: openPlatformScope
    };
})(window);
