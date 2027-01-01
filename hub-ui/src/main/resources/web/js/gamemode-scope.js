/**
 * gamemode-scope.js — 游戏模式「系统设置」视图、三层覆盖编辑模态框、本机 BIOS 管理
 *
 * 共享状态与工具来自 gamemode.js 暴露的 window.GM（本文件只定义函数，运行时才访问 GM）。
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
    function eqi(a, b) { return gm().eqi(a, b); }

    /* ==================== 系统列表 ==================== */

    function catalogOf(key) {
        var map = S().catalogMap || {};
        return key ? (map[key] || null) : null;
    }

    function sortedSystems() {
        var list = (S().catalog || []).filter(function (s) { return s && s.fkMapped && s.key; });
        list.sort(function (a, b) {
            return String(a.name || a.key).localeCompare(String(b.name || b.key));
        });
        return list;
    }

    function filteredSystems() {
        var q = String(S().sysFilter || '').trim().toLowerCase();
        var list = sortedSystems();
        if (!q) return list;
        return list.filter(function (s) {
            return String(s.name || '').toLowerCase().indexOf(q) >= 0 ||
                String(s.key || '').toLowerCase().indexOf(q) >= 0;
        });
    }

    function enter() {
        var s = S();
        if (!s.sysKey || !catalogOf(s.sysKey)) {
            var first = sortedSystems()[0];
            s.sysKey = first ? first.key : null;
            s.sysResolve = null;
            s.sysBios = null;
            s.sysBiosError = null;
            s.sysError = null;
        }
        renderSystemList();
        if (s.sysKey) loadSystemDetail();
        else renderSystemDetail();
    }

    function onCatalogUpdated() {
        var s = S();
        if (s.view !== 'systems') return;
        if (s.sysKey && !catalogOf(s.sysKey)) {
            s.sysKey = null;
            s.sysResolve = null;
            s.sysBios = null;
            s.sysError = null;
        }
        if (!s.sysKey) {
            var first = sortedSystems()[0];
            if (first) s.sysKey = first.key;
        }
        renderSystemList();
        if (s.sysKey) loadSystemDetail();
        else renderSystemDetail();
    }

    function selectSystem(key) {
        var s = S();
        if (!key || s.sysKey === key || !catalogOf(key)) return;
        s.sysKey = key;
        s.sysResolve = null;
        s.sysBios = null;
        s.sysBiosError = null;
        s.sysError = null;
        renderSystemList();
        loadSystemDetail();
    }

    function setFilter(value) {
        S().sysFilter = value || '';
        renderSystemList();
    }

    function renderSystemList() {
        var listEl = byId('gmSystemList');
        if (!listEl) return;
        var s = S();
        if (!(s.catalog || []).length) {
            listEl.innerHTML = '<div class="gm-inline-state">' + E(t('bs_loading')) + '</div>';
            return;
        }
        var items = filteredSystems();
        if (!items.length) {
            listEl.innerHTML = '<div class="gm-inline-state">' + E(t('bs_inherit_no_systems')) + '</div>';
            return;
        }
        listEl.innerHTML = items.map(function (sys) {
            var active = sys.key === s.sysKey;
            var dots = '';
            if (sys.installedCores && sys.installedCores.length) {
                dots += '<span class="gm-dot gm-dot-success" title="' + E(t('bs_platform_playable')) + '"></span>';
            }
            if (sys.hasBios) {
                dots += '<span class="gm-dot gm-dot-accent" title="BIOS"></span>';
            }
            return '<button type="button" class="gm-system-item' + (active ? ' gm-system-active' : '') +
                '" data-action="select-system" data-key="' + E(sys.key) + '">' +
                '<span class="gm-system-item-name">' + E(sys.name || sys.key) + '</span>' +
                '<span class="gm-system-dots">' + dots +
                    '<span class="gm-system-item-key gm-code">' + E(sys.key) + '</span>' +
                '</span>' +
            '</button>';
        }).join('');
    }

    /* ==================== 系统详情 ==================== */

    function loadSystemDetail() {
        var s = S();
        var key = s.sysKey;
        if (!key) { renderSystemDetail(); return; }
        var req = (s.sysReq || 0) + 1;
        s.sysReq = req;
        s.sysLoading = true;
        s.sysError = null;
        renderSystemDetail();
        var pResolve = fetchJSON('/api/resolve?systemKey=' + encodeURIComponent(key))
            .then(function (d) { return { ok: true, data: d }; },
                function (e) { return { ok: false, error: errMsg(e) }; });
        var pBios = fetchJSON('/api/bios/local?systemKey=' + encodeURIComponent(key))
            .then(function (d) { return { ok: true, data: d }; },
                function (e) { return { ok: false, error: errMsg(e) }; });
        Promise.all([pResolve, pBios]).then(function (res) {
            if (req !== s.sysReq || s.sysKey !== key) return;
            s.sysLoading = false;
            var r = res[0], b = res[1];
            if (r.ok) {
                s.sysResolve = r.data || null;
                s.sysError = null;
            } else if (!s.sysResolve) {
                s.sysError = r.error;
            }
            if (b.ok) {
                s.sysBios = b.data || { files: [], cached: [] };
                s.sysBiosError = null;
            } else {
                s.sysBios = { files: [], cached: [] };
                s.sysBiosError = b.error;
            }
            renderSystemDetail();
        });
    }

    function refresh() {
        var s = S();
        if (s.view === 'systems' && s.sysKey) loadSystemDetail();
    }

    function rerenderAll() {
        var s = S();
        if (s.view !== 'systems') return;
        renderSystemList();
        renderSystemDetail();
    }

    function summarySectionHtml(r) {
        if (!r) return '';
        var g = gm();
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
        return '<div class="gm-section">' +
            '<div class="gm-section-head"><div class="gm-section-title">' + E(t('gm_viewing_effective')) + '</div></div>' +
            '<div class="gm-summary-list">' + rows + '</div>' +
        '</div>';
    }

    function biosSectionHtml(s, r) {
        var g = gm();
        var bios = s.sysBios || { files: [], cached: [], serverBios: [] };
        var files = Array.isArray(bios.files) ? bios.files : [];
        var cachedNames = Array.isArray(bios.cached) ? bios.cached : [];
        var serverNames = Array.isArray(bios.serverBios) ? bios.serverBios : [];
        var cachedSet = {};
        cachedNames.forEach(function (n) { cachedSet[String(n).toLowerCase()] = true; });
        var fileSet = {};
        files.forEach(function (n) { fileSet[String(n).toLowerCase()] = true; });
        var serverOnly = [];
        serverNames.forEach(function (n) {
            var name = String(n || '').trim();
            if (!name) return;
            var key = name.toLowerCase();
            if (fileSet[key]) return;
            fileSet[key] = true;
            serverOnly.push(name);
        });
        var html = '<div class="gm-section">' +
            '<div class="gm-section-head">' +
                '<div class="gm-section-title">' + E(t('gm_bios_local_title')) + '</div>' +
                '<button type="button" class="gm-btn gm-btn-sm" data-action="bios-import"' +
                    (s.biosBusy ? ' disabled' : '') + '>' +
                    E(s.biosBusy ? t('gm_bios_importing') : t('gm_bios_import')) + '</button>' +
            '</div>';
        if (s.sysBiosError) {
            html += '<div class="gm-inline-state gm-inline-error">' + E(s.sysBiosError) + '</div>';
        } else if (!files.length && !serverOnly.length) {
            html += '<div class="gm-inline-state">' + E(t('gm_bios_empty')) + '</div>';
        } else {
            html += '<div class="gm-bios-list">';
            files.forEach(function (name) {
                var isCached = !!cachedSet[String(name).toLowerCase()];
                html += '<div class="gm-bios-row">' +
                    '<span class="gm-bios-name">' + E(name) + '</span>' +
                    '<span class="gm-badge ' + (isCached ? 'gm-badge-accent' : 'gm-badge-muted') + '">' +
                        E(isCached ? t('gm_bios_cached') : t('gm_bios_external')) + '</span>' +
                    (isCached
                        ? '<button type="button" class="gm-btn gm-btn-danger gm-btn-sm" data-action="bios-delete" data-name="' +
                            E(name) + '"' + (s.biosBusy ? ' disabled' : '') + '>' + E(t('gm_bios_delete')) + '</button>'
                        : '') +
                '</div>';
            });
            serverOnly.forEach(function (name) {
                html += '<div class="gm-bios-row">' +
                    '<span class="gm-bios-name">' + E(name) + '</span>' +
                    '<span class="gm-badge gm-badge-accent">' + E(t('gm_bios_server')) + '</span>' +
                '</div>';
            });
            html += '</div>';
        }
        var specs = (r && Array.isArray(r.biosSpecs)) ? r.biosSpecs : [];
        if (specs.length) {
            var avail = g.availSet(r);
            html += '<div class="gm-section-head" style="margin-top:4px"><div class="gm-section-title">' +
                E(t('bs_bios')) + '</div></div><div class="gm-bios-spec-list">';
            specs.forEach(function (sp) {
                if (!sp || !sp.file) return;
                html += '<span class="gm-spec-chip">' + E(sp.file) + g.availTagHtml(sp.file, avail) + '</span>';
            });
            html += '</div>';
        }
        html += '</div>';
        return html;
    }

    function renderSystemDetail() {
        var host = byId('gmSystemDetail');
        if (!host) return;
        var s = S();
        if (!s.sysKey) {
            host.innerHTML = '<div class="gm-system-empty">' +
                '<div style="font-size:34px">🎛️</div>' +
                '<div>' + E(t('gm_no_system_selected')) + '</div>' +
                '<div class="gm-muted" style="font-size:12.5px">' + E(t('gm_no_system_detail')) + '</div>' +
            '</div>';
            return;
        }
        if (s.sysLoading && !s.sysResolve) {
            host.innerHTML = gm().loadingHtml(t('bs_loading'));
            return;
        }
        if (s.sysError && !s.sysResolve) {
            host.innerHTML = '<div class="gm-inline-state gm-inline-error">' + E(s.sysError) + '</div>';
            return;
        }
        var sys = catalogOf(s.sysKey) || {};
        var r = s.sysResolve;
        var installed = (sys.installedCores || []).length;
        var html = '<div class="gm-system-head">' +
            '<div>' +
                '<h1 class="gm-system-name">' + E(sys.name || s.sysKey) + '</h1>' +
                '<div class="gm-system-sub">' +
                    '<span class="gm-code">' + E(s.sysKey) + '</span>' +
                    '<span>' + E(t('bs_core')) + ': ' + E(sys.defaultCore || '—') + '</span>' +
                    '<span>' + E(t('bs_about_cores')) + ': ' + E(installed) + '</span>' +
                '</div>' +
            '</div>' +
            '<div class="gm-system-actions">' +
                '<button type="button" class="gm-btn gm-btn-primary" data-action="open-system-scope"' +
                    (r ? '' : ' disabled') + '>' + E(t('gm_edit_system_layer')) + '</button>' +
                '<button type="button" class="gm-btn gm-btn-danger" data-action="system-layer-clear"' +
                    ((r && !s.sysLoading) ? '' : ' disabled') + '>' + E(t('bs_inherit_reset')) + '</button>' +
            '</div>' +
        '</div>' +
        '<div class="gm-muted" style="font-size:12.5px">' + E(t('gm_systems_hint')) + '</div>';
        html += summarySectionHtml(r);
        html += biosSectionHtml(s, r);
        host.innerHTML = html;
    }

    /* ==================== 本机 BIOS 导入 / 删除 ==================== */

    function startBiosImport() {
        var s = S();
        if (s.biosBusy || !s.sysKey) return;
        s.biosImportSystemKey = s.sysKey;
        var input = byId('gmBiosFile');
        if (!input) return;
        try { input.value = ''; } catch (e) { /* ignore */ }
        try { input.click(); } catch (e) { /* ignore */ }
    }

    function onBiosFileChosen() {
        var s = S();
        var input = byId('gmBiosFile');
        var file = (input && input.files && input.files.length) ? input.files[0] : null;
        var key = s.biosImportSystemKey || s.sysKey;
        if (input) { try { input.value = ''; } catch (e) { /* ignore */ } }
        if (!file || !key) return;
        s.biosBusy = true;
        renderSystemDetail();
        var url = '/api/bios/local/import?systemKey=' + encodeURIComponent(key) +
            '&name=' + encodeURIComponent(file.name);
        global.fetch(url, {
            method: 'POST',
            credentials: 'same-origin',
            headers: { 'Content-Type': 'application/octet-stream' },
            body: file
        }).then(function (resp) {
            return resp.text().then(function (txt) {
                var data = null;
                if (txt) { try { data = JSON.parse(txt); } catch (e) { data = null; } }
                if (!resp.ok) {
                    var err = new Error((data && (data.error || data.message)) || ('HTTP ' + resp.status));
                    err.status = resp.status;
                    if (data && data.code) err.code = data.code;
                    throw err;
                }
                return data;
            });
        }).then(function () {
            s.biosBusy = false;
            s.biosImportSystemKey = null;
            toast(t('gm_bios_imported', { name: file.name }), 'success');
            if (s.sysKey === key) loadSystemDetail();
            else renderSystemDetail();
        }).catch(function (e) {
            s.biosBusy = false;
            s.biosImportSystemKey = null;
            toast(t('gm_bios_import_failed') + ': ' + errMsg(e), 'error');
            renderSystemDetail();
        });
    }

    function deleteBios(name) {
        var s = S();
        var key = s.sysKey;
        if (!key || !name || s.biosBusy) return;
        if (typeof global.confirm === 'function' &&
            !global.confirm(t('gm_bios_delete_confirm', { name: name }))) return;
        s.biosBusy = true;
        renderSystemDetail();
        fetchJSON('/api/bios/local?systemKey=' + encodeURIComponent(key) + '&name=' + encodeURIComponent(name),
            { method: 'DELETE' }).then(function () {
            s.biosBusy = false;
            toast(t('gm_bios_deleted', { name: name }), 'success');
            if (s.sysKey === key) loadSystemDetail();
            else renderSystemDetail();
        }, function (e) {
            s.biosBusy = false;
            renderSystemDetail();
            toast(errMsg(e), 'error');
        });
    }

    /* ==================== 系统层动作 ==================== */

    function openSystemScope() {
        var s = S();
        if (!s.sysKey || !s.sysResolve) return;
        var sys = catalogOf(s.sysKey) || {};
        openEditor({
            scope: 'system',
            key: s.sysKey,
            systemKey: s.sysKey,
            title: sys.name || s.sysKey,
            sub: t('bs_layer_system') + ' · ' + s.sysKey
        });
    }

    function clearSystemLayer() {
        var s = S();
        if (!s.sysKey) return;
        var key = s.sysKey;
        fetchJSON('/api/profile/scope?scope=system&key=' + encodeURIComponent(key),
            { method: 'PUT', body: { clear: true } }).then(function () {
            toast(t('gm_layer_cleared'), 'success');
            try { gm().onProfileChanged(); } catch (err) { /* ignore */ }
        }, function (e) {
            toast(errMsg(e), 'error');
        });
    }

    /* ==================== 覆盖层编辑模态框 ==================== */

    function showModal(show) {
        var m = byId('gmModal');
        if (m) m.classList.toggle('gm-hidden', !show);
    }

    function closeModal() {
        var s = S();
        if (s.editor && s.editor.busy) return;
        s.editor = null;
        showModal(false);
        var body = byId('gmModalBody');
        if (body) body.innerHTML = '';
        var foot = byId('gmModalFoot');
        if (foot) { foot.innerHTML = ''; foot.classList.add('gm-hidden'); }
    }

    function escClose() {
        if (S().editor) closeModal();
    }

    function openEditor(opts) {
        var s = S();
        if (!opts || !opts.scope || !opts.key || !global.GM) return;
        var ed = {
            scope: opts.scope,
            key: String(opts.key),
            systemKey: opts.systemKey ? String(opts.systemKey) : '',
            platformId: (opts.platformId != null && opts.platformId !== '') ? opts.platformId : null,
            gameId: (opts.gameId != null && opts.gameId !== '') ? opts.gameId : null,
            title: opts.title || '',
            sub: opts.sub || '',
            resolve: null,
            draft: null,
            loading: true,
            error: null,
            busy: false
        };
        s.editor = ed;
        showModal(true);
        renderEditor();
        var url = '/api/resolve?systemKey=' + encodeURIComponent(ed.systemKey);
        if (ed.platformId != null) url += '&platformId=' + encodeURIComponent(ed.platformId);
        if (ed.gameId != null) url += '&gameId=' + encodeURIComponent(ed.gameId);
        fetchJSON(url).then(function (r) {
            if (s.editor !== ed) return;
            ed.resolve = r || null;
            ed.draft = buildDraft(r, ed.scope);
            ed.loading = false;
            renderEditor();
        }, function (e) {
            if (s.editor !== ed) return;
            ed.loading = false;
            ed.error = errMsg(e);
            renderEditor();
        });
    }

    function buildDraft(r, scope) {
        var d = { core: '', fullscreen: null, extraArgs: '', bios: {} };
        if (!r) return d;
        if (scope === 'system') {
            d.core = (r.core && r.core.system) || '';
            d.fullscreen = (r.fullscreen && r.fullscreen.system != null) ? r.fullscreen.system : null;
            d.extraArgs = (r.extraArgs && r.extraArgs.system) || '';
        } else if (scope === 'platform') {
            d.core = (r.core && r.core.platform) || '';
            d.fullscreen = (r.fullscreen && r.fullscreen.platform != null) ? r.fullscreen.platform : null;
            d.extraArgs = (r.extraArgs && r.extraArgs.platform) || '';
        } else {
            d.core = (r.core && r.core.game) || '';
            d.fullscreen = (r.fullscreen && r.fullscreen.game != null) ? r.fullscreen.game : null;
            d.extraArgs = (r.extraArgs && r.extraArgs.game) || '';
        }
        var groups = (r.bios && r.bios.groups) || [];
        var fk = scope + 'Value';
        for (var i = 0; i < groups.length; i++) {
            var b = groups[i];
            if (!b || !b.id) continue;
            var v = b[fk];
            if (v != null && String(v).trim() !== '') d.bios[b.id] = String(v).trim();
        }
        return d;
    }

    function renderEditor() {
        var s = S();
        var ed = s.editor;
        if (!ed) { showModal(false); return; }
        showModal(true);
        var titleEl = byId('gmModalTitle'), subEl = byId('gmModalSub');
        var body = byId('gmModalBody'), foot = byId('gmModalFoot');
        if (titleEl) titleEl.textContent = ed.title || '';
        if (subEl) subEl.textContent = ed.sub || '';
        if (ed.loading || !ed.draft) {
            if (body) body.innerHTML = gm().loadingHtml(t('bs_loading'));
            if (foot) { foot.innerHTML = ''; foot.classList.add('gm-hidden'); }
            return;
        }
        if (ed.error) {
            if (body) body.innerHTML = '<div class="gm-inline-state gm-inline-error">' + E(ed.error) + '</div>';
            if (foot) {
                foot.innerHTML = '<button type="button" class="gm-btn" data-action="modal-close">' +
                    E(t('bs_cancel')) + '</button>';
                foot.classList.remove('gm-hidden');
            }
            return;
        }
        if (body) body.innerHTML = editorHtml(ed);
        if (foot) {
            foot.innerHTML =
                '<button type="button" class="gm-btn gm-btn-danger" data-action="scope-clear"' +
                    (ed.busy ? ' disabled' : '') + '>' + E(t('bs_inherit_reset')) + '</button>' +
                '<button type="button" class="gm-btn" data-action="modal-close"' +
                    (ed.busy ? ' disabled' : '') + '>' + E(t('bs_cancel')) + '</button>' +
                '<button type="button" class="gm-btn gm-btn-primary" data-action="scope-save"' +
                    (ed.busy ? ' disabled' : '') + '>' + E(ed.busy ? t('gm_saving') : t('bs_inherit_save')) + '</button>';
            foot.classList.remove('gm-hidden');
        }
    }

    function rerenderEditor() {
        if (S().editor) renderEditor();
    }

    function editorHtml(ed) {
        var r = ed.resolve || {};
        var draft = ed.draft || { core: '', fullscreen: null, extraArgs: '', bios: {} };
        return '<div class="gm-editor">' +
            '<div class="gm-muted" style="font-size:12.5px">' + E(t('gm_scope_hint')) + '</div>' +
            coreRowHtml(r, draft, ed.scope) +
            fullscreenRowHtml(r, draft) +
            extraArgsRowHtml(r, draft) +
            biosRowsHtml(r, draft) +
        '</div>';
    }

    function coreRowHtml(r, draft, scope) {
        var g = gm();
        var core = r.core || {};
        var cands = core.candidates || [];
        var rec = null;
        for (var i = 0; i < cands.length; i++) {
            if (cands[i] && cands[i].recommended) { rec = cands[i]; break; }
        }
        var effText = core.effective ? g.coreDisplayName(cands, core.effective) : t('bs_core_missing');
        var autoLabel = (scope === 'system' ? t('bs_core_auto') : t('bs_core_inherit')) +
            (rec ? ' · ' + g.coreShortName(rec) : '');
        var ctrl = '<select class="gm-select" data-draft="core">' +
            '<option value=""' + (!draft.core ? ' selected' : '') + '>' + E(autoLabel) + '</option>';
        var hasDraft = false;
        var list = cands.slice().sort(function (a, b) {
            if (!!(a && a.recommended) !== !!(b && b.recommended)) return (a && a.recommended) ? -1 : 1;
            return String(g.coreShortName(a)).localeCompare(String(g.coreShortName(b)));
        });
        for (var j = 0; j < list.length; j++) {
            var c = list[j];
            if (!c || !c.coreId) continue;
            var sel = eqi(draft.core, c.coreId);
            if (sel) hasDraft = true;
            var label = (c.recommended ? '★ ' : '') + g.coreShortName(c) + (c.displayName ? ' — ' + c.displayName : '');
            ctrl += '<option value="' + E(c.coreId) + '"' + (sel ? ' selected' : '') + '>' + E(label) + '</option>';
        }
        if (draft.core && !hasDraft) {
            ctrl += '<option value="' + E(draft.core) + '" selected>' + E(draft.core) + '</option>';
        }
        ctrl += '</select>';
        var warnings = (core.warnings || []).join(' · ');
        return '<div class="gm-editor-row">' +
            '<div class="gm-editor-row-head">' +
                '<span class="gm-editor-row-title">' + E(t('bs_core')) + '</span>' +
                g.srcTagHtml(core.source) +
                '<span class="gm-editor-effective">' + E(t('bs_effective')) + ': ' + E(effText) + '</span>' +
            '</div>' + ctrl +
            (warnings ? '<div class="gm-muted" style="font-size:12px">' + E(warnings) + '</div>' : '') +
        '</div>';
    }

    function fullscreenRowHtml(r, draft) {
        var fs = r.fullscreen || {};
        var eff = fs.effective === false ? t('bs_fullscreen_off') : t('bs_fullscreen_on');
        var v = draft.fullscreen === true ? 'true' : (draft.fullscreen === false ? 'false' : '');
        return '<div class="gm-editor-row">' +
            '<div class="gm-editor-row-head">' +
                '<span class="gm-editor-row-title">' + E(t('bs_fullscreen')) + '</span>' +
                gm().srcTagHtml(fs.source) +
                '<span class="gm-editor-effective">' + E(t('bs_effective')) + ': ' + E(eff) + '</span>' +
            '</div>' +
            '<select class="gm-select" data-draft="fullscreen">' +
                '<option value=""' + (v === '' ? ' selected' : '') + '>' + E(t('bs_fullscreen_inherit')) + '</option>' +
                '<option value="true"' + (v === 'true' ? ' selected' : '') + '>' + E(t('bs_fullscreen_on')) + '</option>' +
                '<option value="false"' + (v === 'false' ? ' selected' : '') + '>' + E(t('bs_fullscreen_off')) + '</option>' +
            '</select>' +
        '</div>';
    }

    function extraArgsRowHtml(r, draft) {
        var ex = r.extraArgs || {};
        var eff = ex.effective || '';
        return '<div class="gm-editor-row">' +
            '<div class="gm-editor-row-head">' +
                '<span class="gm-editor-row-title">' + E(t('bs_extra_args')) + '</span>' +
                gm().srcTagHtml(ex.source) +
                (eff ? '<span class="gm-editor-effective">' + E(t('bs_effective')) + ': ' + E(eff) + '</span>' : '') +
            '</div>' +
            '<input class="gm-input" type="text" data-draft="extraArgs" placeholder="' +
                E(t('bs_extra_args_placeholder')) + '" value="' + E(draft.extraArgs || '') + '">' +
        '</div>';
    }

    function biosRowsHtml(r, draft) {
        var groups = (r.bios && r.bios.groups) || [];
        if (!groups.length) {
            return '<div class="gm-editor-row"><div class="gm-editor-row-head">' +
                '<span class="gm-editor-row-title">' + E(t('bs_bios')) + '</span>' +
                '<span class="gm-muted" style="font-size:12px">' + E(t('bs_bios_no_groups')) + '</span>' +
            '</div></div>';
        }
        var avail = gm().availSet(r);
        var serverBios = Array.isArray(r && r.serverBios) ? r.serverBios : [];
        var out = '';
        for (var i = 0; i < groups.length; i++) {
            if (groups[i]) out += biosRowHtml(groups[i], draft, avail, serverBios);
        }
        return out;
    }

    /** Server-side BIOS names not already present in the catalog item list. */
    function extraServerNames(items, serverBios) {
        var seen = {};
        (items || []).forEach(function (x) { if (x) seen[String(x).toLowerCase()] = true; });
        var out = [];
        (serverBios || []).forEach(function (x) {
            var name = String(x || '').trim();
            if (!name) return;
            var key = name.toLowerCase();
            if (seen[key]) return;
            seen[key] = true;
            out.push(name);
        });
        return out;
    }

    function safeDomId(id) {
        return 'gmBiosDl_' + String(id).replace(/[^A-Za-z0-9_-]/g, '_');
    }

    function biosRowHtml(b, draft, avail, serverBios) {
        var g = gm();
        var type = String((b && b.type) || 'one').toLowerCase();
        var dv = (draft.bios && draft.bios[b.id] != null) ? String(draft.bios[b.id]) : '';
        var defaultText = g.defaultBiosLabel(b);
        var inheritLabel = t('bs_bios_inherit') + (defaultText ? ' · ' + defaultText : '');
        var ctrl = '';
        if (type === 'one' && b.allowCustom) {
            var listId = safeDomId(b.id);
            var dl = '';
            var allItems = (b.items || []).concat(b.optionalItems || [],
                extraServerNames((b.items || []).concat(b.optionalItems || []), serverBios));
            for (var i = 0; i < allItems.length; i++) {
                var item = allItems[i];
                if (!item) continue;
                var st = g.availState(item, avail);
                dl += '<option value="' + E(item) + '" label="' +
                    E(g.availMark(st) + g.availLabel(st)) + '"></option>';
            }
            ctrl = '<input class="gm-input" type="text" data-draft="bios" data-group="' + E(b.id) +
                '" list="' + E(listId) + '" placeholder="' + E(inheritLabel) + '" value="' + E(dv) + '">' +
                '<datalist id="' + E(listId) + '">' + dl + '</datalist>';
        } else if (type === 'one' || type === 'profile') {
            var options;
            if (type === 'one') {
                options = (b.items || []).slice();
            } else {
                options = (b.profiles || []).map(function (p) { return p && p.id ? p.id : ''; })
                    .filter(function (x) { return !!x; });
            }
            ctrl = '<select class="gm-select" data-draft="bios" data-group="' + E(b.id) + '">' +
                '<option value="">' + E(inheritLabel) + '</option>';
            var found = false;
            for (var j = 0; j < options.length; j++) {
                var val = String(options[j]);
                if (!val) continue;
                var sel = (type === 'one') ? eqi(dv, val) : (dv === val);
                if (sel) found = true;
                var text;
                if (type === 'one') {
                    var st1 = g.availState(val, avail);
                    text = val + '  ' + g.availMark(st1) + g.availLabel(st1);
                } else {
                    var prof = g.findProfile(b, val);
                    text = (prof && (prof.title || prof.id)) || val;
                }
                ctrl += '<option value="' + E(val) + '"' + (sel ? ' selected' : '') + '>' + E(text) + '</option>';
            }
            if (dv && !found) {
                ctrl += '<option value="' + E(dv) + '" selected>' + E(dv) + '</option>';
            }
            ctrl += '</select>';
        } else if (type === 'multi') {
            var listId2 = safeDomId(b.id);
            var baseItems2 = (b.items || []).concat(b.optionalItems || []);
            var items2 = baseItems2.concat(extraServerNames(baseItems2, serverBios));
            var dl2 = '';
            for (var k = 0; k < items2.length; k++) {
                if (!items2[k]) continue;
                var stm = g.availState(items2[k], avail);
                dl2 += '<option value="' + E(items2[k]) + '" label="' +
                    E(g.availMark(stm) + g.availLabel(stm)) + '"></option>';
            }
            ctrl = '<input class="gm-input" type="text" data-draft="bios" data-group="' + E(b.id) +
                '" list="' + E(listId2) + '" placeholder="' + E(t('gm_bios_multi_placeholder')) +
                '" value="' + E(dv) + '">' +
                '<datalist id="' + E(listId2) + '">' + dl2 + '</datalist>';
        } else {
            ctrl = '<div class="gm-bios-spec-list">' + g.biosItemsChips(b.items || [], avail) + '</div>';
        }
        var title = t('bs_bios') + ' · ' + (b.title || b.id);
        return '<div class="gm-editor-row">' +
            '<div class="gm-editor-row-head">' +
                '<span class="gm-editor-row-title">' + E(title) + '</span>' +
                '<span class="gm-badge ' + (b.required ? 'gm-badge-accent' : 'gm-badge-muted') + '">' +
                    E(b.required ? t('bs_bios_required') : t('bs_bios_optional')) + '</span>' +
                g.srcTagHtml(b.source) +
                '<span class="gm-editor-effective">' + E(t('bs_effective')) + ': ' +
                    g.effectiveBiosHtml(b, avail) + '</span>' +
            '</div>' + ctrl +
        '</div>';
    }

    function onDraftEvent(el) {
        var s = S();
        var ed = s.editor;
        if (!ed || !ed.draft || !el) return;
        var field = el.getAttribute('data-draft');
        if (field === 'core') {
            ed.draft.core = el.value || '';
        } else if (field === 'fullscreen') {
            ed.draft.fullscreen = el.value === 'true' ? true : (el.value === 'false' ? false : null);
        } else if (field === 'extraArgs') {
            ed.draft.extraArgs = el.value == null ? '' : String(el.value);
        } else if (field === 'bios') {
            var gid = el.getAttribute('data-group') || '';
            if (gid) {
                ed.draft.bios = ed.draft.bios || {};
                ed.draft.bios[gid] = el.value == null ? '' : String(el.value);
            }
        }
    }

    function scopeSave() {
        var s = S();
        var ed = s.editor;
        if (!ed || !ed.draft || ed.busy) return;
        var d = ed.draft;
        var biosOut = {};
        var bios = d.bios || {};
        Object.keys(bios).forEach(function (gid) {
            var v = String(bios[gid] == null ? '' : bios[gid]).trim();
            if (v) biosOut[gid] = v;
        });
        var body = {
            core: String(d.core || '').trim(),
            fullscreen: (d.fullscreen === true || d.fullscreen === false) ? d.fullscreen : null,
            extraArgs: String(d.extraArgs || '').trim(),
            bios: biosOut
        };
        ed.busy = true;
        renderEditor();
        var url = '/api/profile/scope?scope=' + encodeURIComponent(ed.scope) + '&key=' + encodeURIComponent(ed.key);
        fetchJSON(url, { method: 'PUT', body: body }).then(function () {
            ed.busy = false;
            closeModal();
            toast(t('bs_inherit_saved'), 'success');
            try { gm().onProfileChanged(); } catch (err) { /* ignore */ }
        }, function (e) {
            ed.busy = false;
            renderEditor();
            toast(errMsg(e), 'error');
        });
    }

    function scopeClear() {
        var s = S();
        var ed = s.editor;
        if (!ed || ed.busy) return;
        ed.busy = true;
        renderEditor();
        var url = '/api/profile/scope?scope=' + encodeURIComponent(ed.scope) + '&key=' + encodeURIComponent(ed.key);
        fetchJSON(url, { method: 'PUT', body: { clear: true } }).then(function () {
            ed.busy = false;
            closeModal();
            toast(t('gm_layer_cleared'), 'success');
            try { gm().onProfileChanged(); } catch (err) { /* ignore */ }
        }, function (e) {
            ed.busy = false;
            renderEditor();
            toast(errMsg(e), 'error');
        });
    }

    /* ==================== 动作分发 ==================== */

    function onAction(action, el) {
        switch (action) {
            case 'select-system': selectSystem(el.getAttribute('data-key') || ''); break;
            case 'open-system-scope': openSystemScope(); break;
            case 'system-layer-clear': clearSystemLayer(); break;
            case 'bios-import': startBiosImport(); break;
            case 'bios-delete': deleteBios(el.getAttribute('data-name') || ''); break;
            case 'modal-close': closeModal(); break;
            case 'scope-clear': scopeClear(); break;
            case 'scope-save': scopeSave(); break;
            default: break;
        }
    }

    global.GMScope = {
        enter: enter,
        refresh: refresh,
        rerenderAll: rerenderAll,
        rerenderEditor: rerenderEditor,
        onCatalogUpdated: onCatalogUpdated,
        onAction: onAction,
        onDraftEvent: onDraftEvent,
        onBiosFileChosen: onBiosFileChosen,
        escClose: escClose,
        openEditor: openEditor,
        setFilter: setFilter
    };
})(window);
