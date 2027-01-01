/**
 * sound-engine.js — 菜单音效引擎（主题自定义音频文件 / WebAudio 合成）
 *
 * 由主题的 sounds 配置（enabled / volume / events）与用户本地偏好共同控制。
 *   - 旧主题只有 enabled / volume：使用内置 WebAudio 合成音色；
 *   - 主题可通过 sounds.events 为 click / toggle / back / error / launch / startup
 *     指定 { type:'file', src, volume } 或 { type:'synth', wave, freq, freqEnd, duration, delay, volume }。
 * 任何环境（无 AudioContext、被策略拦截、文件加载失败）下都必须保持静默，不能影响导航。
 */
(function (global) {
    'use strict';

    var STORAGE_KEY = 'bs.sound';

    function readPrefs() {
        try {
            var raw = global.localStorage ? global.localStorage.getItem(STORAGE_KEY) : null;
            if (!raw) return {};
            var parsed = JSON.parse(raw);
            return (parsed && typeof parsed === 'object') ? parsed : {};
        } catch (e) {
            return {};
        }
    }

    function writePrefs(prefs) {
        try {
            if (global.localStorage) {
                global.localStorage.setItem(STORAGE_KEY, JSON.stringify(prefs || {}));
            }
        } catch (e) { /* ignore */ }
    }

    var SoundEngine = {
        _ctx: null,
        _theme: { enabled: true, volume: 0.5, events: {} },
        _audioCache: {},
        _prefs: null,

        /* ---------- 主题配置（由 BSTheme.apply 调用） ---------- */
        setTheme: function (sounds) {
            var s = (sounds && typeof sounds === 'object') ? sounds : {};
            var events = {};
            if (s.events && typeof s.events === 'object') {
                var names = Object.keys(s.events);
                for (var i = 0; i < names.length; i++) {
                    var name = names[i];
                    var cfg = s.events[name];
                    if (!cfg || typeof cfg !== 'object') continue;
                    if (cfg.type === 'file') {
                        var src = (typeof cfg.src === 'string') ? cfg.src.trim() : '';
                        if (!src || !this._isSafeSrc(src)) continue;
                        events[name] = {
                            type: 'file',
                            src: src,
                            volume: this._clampVol(cfg.volume, 0.8)
                        };
                    } else if (cfg.type === 'synth') {
                        events[name] = {
                            type: 'synth',
                            wave: (typeof cfg.wave === 'string' && cfg.wave) ? cfg.wave : 'sine',
                            freq: this._numOr(cfg.freq, 440),
                            freqEnd: this._numOr(cfg.freqEnd, this._numOr(cfg.freq, 440)),
                            duration: Math.max(0.01, Math.min(4, this._numOr(cfg.duration, 0.15))),
                            delay: Math.max(0, Math.min(4, this._numOr(cfg.delay, 0))),
                            volume: this._clampVol(cfg.volume, 0.3)
                        };
                    }
                }
            }
            this._theme = {
                enabled: s.enabled !== false,
                volume: this._clampVol(s.volume, 0.5),
                events: events
            };
        },

        _numOr: function (v, fallback) {
            var n = Number(v);
            return (v != null && v !== '' && isFinite(n)) ? n : fallback;
        },

        _clampVol: function (v, fallback) {
            var n = Number(v);
            if (v == null || v === '' || !isFinite(n)) n = fallback;
            return Math.max(0, Math.min(1, n));
        },

        /* 仅允许同源相对路径，拒绝外链与路径穿越 */
        _isSafeSrc: function (src) {
            if (typeof src !== 'string') return false;
            if (!src || src.indexOf('..') !== -1) return false;
            if (src.charAt(0) !== '/' || src.charAt(1) === '/') return false;
            return /^\/[A-Za-z0-9_\-\/\.\?=&%]+$/.test(src);
        },

        _prefState: function () {
            if (!this._prefs) this._prefs = readPrefs();
            return this._prefs;
        },

        isEnabled: function () {
            var p = this._prefState();
            if (typeof p.enabled === 'boolean') return p.enabled;
            return this._theme.enabled !== false;
        },

        volume: function () {
            var p = this._prefState();
            if (typeof p.volume === 'number' && isFinite(p.volume)) {
                return Math.max(0, Math.min(1, p.volume));
            }
            return this._theme.volume;
        },

        setEnabled: function (enabled) {
            var p = this._prefState();
            p.enabled = !!enabled;
            writePrefs(p);
        },

        setVolume: function (volume) {
            var v = Number(volume);
            if (!isFinite(v)) return;
            var p = this._prefState();
            p.volume = Math.max(0, Math.min(1, v));
            writePrefs(p);
        },

        _ensureContext: function () {
            if (this._ctx) return this._ctx;
            var Ctor = global.AudioContext || global.webkitAudioContext;
            if (!Ctor) return null;
            try {
                this._ctx = new Ctor();
            } catch (e) {
                this._ctx = null;
            }
            return this._ctx;
        },

        /* ---------- 播放命名音效：click / back / startup / launch / error / toggle ---------- */
        play: function (name) {
            if (!this.isEnabled()) return;
            try {
                var vol = this.volume();
                if (vol <= 0) return;
                var custom = (this._theme && this._theme.events) ? this._theme.events[name] : null;
                if (custom && custom.type === 'file') {
                    this._playFile(custom, vol);
                    return;
                }
                var ctx = this._ensureContext();
                if (!ctx) return;
                if (ctx.state === 'suspended' && typeof ctx.resume === 'function') {
                    var p = ctx.resume();
                    if (p && typeof p.catch === 'function') p.catch(function () { /* ignore */ });
                }
                if (custom && custom.type === 'synth') {
                    this._tone(ctx, custom.wave, custom.freq, custom.freqEnd, custom.duration, custom.delay, custom.volume * vol);
                    return;
                }
                switch (name) {
                    case 'back':
                        this._tone(ctx, 'sine', 520, 300, 0.07, 0, 0.16 * vol);
                        break;
                    case 'startup':
                        this._tone(ctx, 'sine', 440, 660, 0.16, 0, 0.2 * vol);
                        this._tone(ctx, 'sine', 660, 990, 0.22, 0.12, 0.2 * vol);
                        break;
                    case 'launch':
                        this._tone(ctx, 'triangle', 330, 660, 0.14, 0, 0.2 * vol);
                        this._tone(ctx, 'triangle', 660, 880, 0.16, 0.1, 0.18 * vol);
                        break;
                    case 'error':
                        this._tone(ctx, 'sawtooth', 220, 180, 0.18, 0, 0.14 * vol);
                        break;
                    case 'toggle':
                        this._tone(ctx, 'sine', 700, 700, 0.05, 0, 0.14 * vol);
                        break;
                    case 'click':
                    default:
                        this._tone(ctx, 'sine', 880, 1180, 0.045, 0, 0.13 * vol);
                        break;
                }
            } catch (e) {
                // 音效不是关键路径
            }
        },

        /* 播放主题自带音频文件（同一 src 复用 Audio 对象，避免重复解码） */
        _playFile: function (cfg, masterVol) {
            try {
                var vol = Math.max(0, Math.min(1, cfg.volume * masterVol));
                if (vol <= 0) return;
                var audio = this._audioCache[cfg.src];
                if (!audio) {
                    if (typeof global.Audio !== 'function') return;
                    audio = new global.Audio(cfg.src);
                    audio.preload = 'auto';
                    this._audioCache[cfg.src] = audio;
                }
                audio.volume = vol;
                try { audio.currentTime = 0; } catch (e) { /* ignore */ }
                var ret = audio.play();
                if (ret && typeof ret.catch === 'function') ret.catch(function () { /* ignore */ });
            } catch (e) { /* ignore */ }
        },

        _tone: function (ctx, type, freqStart, freqEnd, duration, delay, peakGain) {
            try {
                var now = ctx.currentTime + (delay || 0);
                var osc = ctx.createOscillator();
                var gain = ctx.createGain();
                osc.type = type || 'sine';
                osc.frequency.setValueAtTime(Math.max(20, freqStart), now);
                if (freqEnd && freqEnd !== freqStart) {
                    osc.frequency.exponentialRampToValueAtTime(Math.max(20, freqEnd), now + duration);
                }
                gain.gain.setValueAtTime(0.0001, now);
                gain.gain.exponentialRampToValueAtTime(Math.max(0.0002, peakGain), now + Math.min(0.02, duration / 3));
                gain.gain.exponentialRampToValueAtTime(0.0001, now + duration);
                osc.connect(gain);
                gain.connect(ctx.destination);
                osc.start(now);
                osc.stop(now + duration + 0.03);
            } catch (e) { /* ignore */ }
        }
    };

    global.SoundEngine = SoundEngine;
})(window);
