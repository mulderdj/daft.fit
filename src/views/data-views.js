import { compatibilityProblem, esc } from './compatibility.js';
import { startPlatform } from '../platform/index.js';
import { xf, exists, existance, validate, equals, isNumber, last, empty, avg, toFixed, formatDate, } from '../functions.js';
import { formatTime } from '../utils.js';
import { models } from '../models/models.js';
import { db } from '../db.js';
import { ControlMode } from '../ble/enums.js';
import { DialogMsg } from '../models/enums.js';
import { formatReminderSetting, nextReminderSetting } from '../fuelling.js';
import { formatSpinDownSetting, formatSpinDownStatus } from '../spin-down.js';
import { CHATTINESS, cleanChattiness, chattinessLabel } from '../voice-coach/coach.js';
import { TONES, cleanTone, toneLabel } from '../voice-coach/phrases.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { LocalStorageItem } from '../storage/local-storage.js';
import { createLocalSpeech } from '../voice-coach/speech.js';
import { GEMINI_VOICES } from '../voice-coach/gemini-speech.js';
import { applyMaterialTheme, clearMaterialTheme, extractSeedFromFile, normalizeSeed } from '../theme-material.js';
import { showToast } from './toast.js';
import { mapKeyFor, withMapKey } from './charts/map-keys.js';

/**
 * Bind pointer, click, and keyboard (Enter/Space) activation on an element
 * without double-firing on real pointer clicks, while keeping synthetic
 * pointerup and click events working.
 * @param {Element | null} el
 * @param {(e: Event) => void} fn
 * @param {AddEventListenerOptions} [opts]
 */
function bindActivate(el, fn, opts) {
    if(!el) return;
    let lastPointerUp = 0;
    /** @type {{x: number, y: number} | null} */
    let down = null;
    el.addEventListener('pointerdown', (e) => {
        const pe = /** @type {PointerEvent} */ (e);
        down = Number.isFinite(pe.clientX) ? {x: pe.clientX, y: pe.clientY} : null;
    }, opts);
    el.addEventListener('pointerup', (e) => {
        const pe = /** @type {PointerEvent} */ (e);
        if(pe.button && pe.button !== 0) { down = null; return; }
        if(down && Number.isFinite(pe.clientX) && Math.hypot(pe.clientX - down.x, pe.clientY - down.y) > 12) {
            down = null;
            return;
        }
        down = null;
        lastPointerUp = Date.now();
        fn(e);
    }, opts);
    el.addEventListener('click', (e) => {
        if(Date.now() - lastPointerUp < 400) return;
        fn(e);
    }, opts);
    const nativeInteractive = el.localName === 'button' || el.localName === 'a' || el.localName === 'input' || el.localName === 'select';
    if(!nativeInteractive) {
        if(!el.hasAttribute('role')) el.setAttribute('role', 'button');
        if(!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '0');
        el.addEventListener('keydown', (e) => {
            const ke = /** @type {KeyboardEvent} */ (e);
            if(ke.key === 'Enter' || ke.key === ' ') {
                ke.preventDefault();
                fn(e);
            }
        }, opts);
    }
}


//
// DataView
//
// Usage:
// <data-view id="count-value" prop="db:count">--</data-view>
//
// Template Method:
// overwrite methods to augment the general logic
//
// getDefaults() -> setup default and fallback values
// config()      -> work with attributes and props here
// subs()        -> subscribe to events or db
// unsubs()      -> executes after abort signal
// getValue()    -> getter for the value for state from a complex prop say an object or array
// onUpdate()    -> determine the rules for state update that will trigger rendering
// transform()   -> apply transforming functions to state just before rendering
//
class DataView extends HTMLElement {
    constructor() {
        super();
        this.state = '';
        this.postInit();
    }
    postInit() { return; }
    static get observedAttributes() {
        return ['disabled'];
    }
    attributeChangedCallback(name, oldValue, newValue) {
        if(equals(name, 'disabled')) {
            this.disabled = exists(newValue) ? true : false;
        }
    }
    getDefaults() {
        return { prop: '', };
    }
    config() {
        return;
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.prop     = existance(this.getAttribute('prop'), this.getDefaults().prop);
        this.disabled = this.hasAttribute('disabled');

        this.config();
        this.subs();
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
        this.unsubs();
    }
    unsubs() {}
    getValue(propValue) {
        return propValue;
    }
    shouldUpdate(value) {
        return !equals(value, this.state) && !this.disabled;
    }
    updateState(value) {
        this.state = value;
    }
    onUpdate(propValue) {
        const value = this.getValue(propValue);

        if(this.shouldUpdate(value)) {
            this.updateState(value);
            this.render();
        }
    }
    transform(state) {
        return state;
    }
    render() {
        this.textContent = this.transform(this.state);
    }
}

customElements.define('data-view', DataView);


class AutoStartCounter extends HTMLElement {
    constructor() {
        super();
        this.isVisible = false;
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        xf.sub('ui:autoStartCounter', this.onUpdate.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onUpdate(value) {
        if(value === -1) {
            this.hide();
        } else {
            if(!this.isVisible) {
                this.show();
            }
            this.render(value);
        }
    }
    show() {
        this.classList.add('active');
    }
    hide() {
        this.classList.remove('active');
    }
    render(value) {
        this.textContent = value;
    }
}

customElements.define('auto-start-counter', AutoStartCounter);

class ModeLockToggle extends HTMLElement {
    constructor() {
        super();
        this.isOn = false;
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };
        this.$icon = this.querySelector('.mode-lock--toggle--icon');
        this.$use = this.querySelector('use');
        this.setAttribute('role', 'button');
        if(!this.hasAttribute('tabindex')) this.setAttribute('tabindex', '0');

        this.addEventListener('click', this.onToggle.bind(this), this.signal);
        this.addEventListener('keydown', e => {
            if(e.key === 'Enter' || e.key === ' ') { e.preventDefault(); this.onToggle(); }
        }, this.signal);
        xf.sub('db:lock', this.onUpdate.bind(this), this.signal);
        this.isOn = Boolean(db.lock);
        this.render();
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onUpdate(value) {
        this.isOn = Boolean(value);
        this.render();
    }
    onToggle() {
        xf.dispatch('ui:lock-set');
    }
    render() {
        this.classList.toggle('active', this.isOn);
        this.setAttribute('aria-pressed', String(this.isOn));
        const label = this.isOn ? t('dv.unlock') : t('dv.lock');
        this.setAttribute('aria-label', label);
        this.title = label;
        if(this.$use) {
            this.$use.setAttribute('href', this.isOn ? '#icon-lock' : '#icon-lock_open');
        }
    }
}

customElements.define('mode-lock-toggle', ModeLockToggle);


class TimerTime extends DataView {
    getDefaults() {
        return {
            format: 'hh:mm:ss',
            prop:   'db:elapsed',
        };
    }
    config() {
        this.format = existance(this.getAttribute('format'), this.getDefaults().format);
    }
    transform(state) {
        return formatTime({value: this.state, format: this.format, unit: 'seconds'});
    }
}

customElements.define('timer-time', TimerTime);


class IntervalTime extends DataView {
    getDefaults() {
        return {
            format: 'mm:ss',
            prop:   'db:lapTime',
        };
    }
    config() {
        this.format = existance(this.getAttribute('format'), this.getDefaults().format);
    }
    transform(state) {
        return formatTime({value: this.state, format: this.format, unit: 'seconds'});
    }
}

customElements.define('interval-time', IntervalTime);

class SpeedValue extends DataView {
    postInit() {
        this.measurement = this.getDefaults().measurement;
    }
    getDefaults() {
        return {
            prop: 'db:speed',
            measurement: 'metric',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        xf.sub(`db:measurement`, this.onMeasurement.bind(this), this.signal);
    }
    onMeasurement(measurement) {
        this.measurement = measurement;
    }
    format(value, measurement = 'metric') {
        if(equals(measurement, 'imperial')) {
            value = `${models.speed.mpsToMph(value).toFixed(1)}`;
        } else {
            value = `${(models.speed.mpsToKmh(value)).toFixed(1)}`;
        }
        return value;
    }
    transform(state) {
        return this.format(state, this.measurement);
    }
}

customElements.define('speed-value', SpeedValue);

class SpeedVirtual extends SpeedValue {
    getDefaults() {
        return {
            prop: 'db:speedVirtual',
            measurement: 'metric',
        };
    }
}

customElements.define('speed-virtual', SpeedVirtual);

class SpeedSwitch extends SpeedValue {
    postInit() {
        this.measurement = this.getDefaults().measurement;
    }
    getDefaults() {
        return {
            prop: '',
            measurement: 'metric',
        };
    }
    subs() {
        xf.sub(`db:speed`,        this.onSpeed.bind(this), this.signal);
        xf.sub(`db:speedVirtual`, this.onSpeedVirtual.bind(this), this.signal);
        xf.sub(`db:measurement`,  this.onMeasurement.bind(this), this.signal);
        xf.sub(`db:sources`,      this.onSources.bind(this), this.signal);
    }
    // as a ride records it (models.js): the measured speed (a sensor, or GPS
    // outdoors) when chosen, or when there is one and no speed from power
    onSpeed(value) {
        this.measured = Number(value) || 0;
        this.show();
    }
    onSpeedVirtual(value) {
        this.virtual = Number(value) || 0;
        this.show();
    }
    onSources(sources) {
        this.source = sources.virtualState;
        this.show();
    }
    show() {
        const measured = this.measured ?? 0, virtual = this.virtual ?? 0;
        const useMeasured = equals(this.source, 'speed') || (measured > 0 && !(virtual > 0));
        this.onUpdate(useMeasured ? measured : virtual);
    }
}

customElements.define('speed-switch', SpeedSwitch);


class DistanceValue extends DataView {
    postInit() {
        this.measurement = this.getDefaults().measurement;
    }
    getDefaults() {
        return {
            prop: 'db:distance',
            measurement: 'metric',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        xf.sub(`db:measurement`, this.onMeasurement.bind(this), this.signal);
    }
    onMeasurement(measurement) {
        this.measurement = measurement;
    }
    metersToYards(meters) {
        return 1.09361 * meters;
    }
    format(meters, measurement = 'metric') {
        let value   = `0`;
        const km    = (meters / 1000);
        const miles = (meters / 1609.34);
        const yards = this.metersToYards(meters);

        if(equals(measurement, 'imperial')) {
            const yardsTemplate = `${(this.metersToYards(meters)).toFixed(0)}`;
            const milesTemplate = `${miles.toFixed(2)}`;
            return value = (yards < 1609.34) ? yardsTemplate : milesTemplate;
        } else {
            const metersTemplate = `${meters.toFixed(0)}`;
            const kmTemplate = `${km.toFixed(2)}`;
            return value = (meters < 1000) ? metersTemplate : kmTemplate;
        }
    }
    transform(state) {
        return this.format(state, this.measurement);
    }
}

customElements.define('distance-value', DistanceValue);


class AltitudeValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:altitude',
        };
    }
    transform(state) {
        return (state).toFixed(1);
    }
}

customElements.define('altitude-value', AltitudeValue);


class AscentValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:ascent',
        };
    }
    transform(state) {
        return (state).toFixed(1);
    }
}

customElements.define('ascent-value', AscentValue);


class CadenceValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:cadence',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('cadence-value', CadenceValue);

class CadenceLapValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:cadenceLap',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('cadence-lap-value', CadenceLapValue);

class CadenceAvgValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:cadenceAvg',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('cadence-avg-value', CadenceAvgValue);


class CadenceTarget extends DataView {
    getDefaults() {
        return {
            prop: 'db:cadenceTarget',
        };
    }
    transform(state) {
        if(equals(state, 0)) {
            return '';
        }

        return state;
    }
}

customElements.define('cadence-target', CadenceTarget);


class CadenceGroup extends DataView {
    getDefaults() {
        return {
            prop: 'db:cadenceTarget',
        };
    }
    config() {
        this.$main = this.querySelector('cadence-value');
        this.$aux = this.querySelector('cadence-target');
    }
    render() {
        if(equals(this.state, 0)) {
            this.$main.classList.remove('active');
            this.$aux.classList.remove('active');
        } else {
            this.$main.classList.add('active');
            this.$aux.classList.add('active');
        }
    }
}

customElements.define('cadence-group', CadenceGroup);


class HeartRateValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:heartRate',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('heart-rate-value', HeartRateValue);

class HeartRateLapValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:heartRateLap',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('heart-rate-lap-value', HeartRateLapValue);

class HeartRateAvgValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:heartRateAvg',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('heart-rate-avg-value', HeartRateAvgValue);

class HeartRateMaxValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:heartRateMax',
        };
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('heart-rate-max-value', HeartRateMaxValue);


class SmO2Value extends DataView {
    getDefaults() {
        return {
            prop: 'db:smo2',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }

    // this.style = 'color: #2A5F97';
    // this.style = 'color: #278B65';
    // this.style = 'color: #D72A1C';
    transform(state) {
        return toFixed(state, 1);
    }
}

customElements.define('smo2-value', SmO2Value);


class THbValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:thb',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        return toFixed(state, 2);
    }
}

customElements.define('thb-value', THbValue);


class CoreBodyTemperatureValue extends DataView {
    postInit() {
        this.measurement = this.getDefaults().measurement;
    }
    getDefaults() {
        return {
            prop: 'db:coreBodyTemperature',
            measurement: 'metric',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        xf.sub(`db:measurement`, this.onMeasurement.bind(this), this.signal);
    }
    onMeasurement(measurement) {
        this.measurement = measurement;
    }
    celsiusToFahrenheit(celsius) {
        return Math.round(((celsius * 9/5) + 32) * 100) / 100;
    }
    format(temperature, measurement = 'metric') {
        if(equals(measurement, 'imperial')) {
            return this.celsiusToFahrenheit(temperature);
        }

        if(equals(measurement, 'metric')) {
            return toFixed(temperature);
        }

        return toFixed(temperature);
    }
    transform(state) {
        return this.format(state, this.measurement);
    }
}

customElements.define('core-body-temperature-value', CoreBodyTemperatureValue);


class SkinTemperatureValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:skinTemperature',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        return toFixed(state, 2);
    }
}

customElements.define('skin-temperature-value', SkinTemperatureValue);


class WorkoutTextEvent extends DataView {
    getDefaults() {
        return {
            prop: 'db:workoutTextEvent',
        };
    }
    render() {
        const message = this.transform(this.state);

        this.textContent = message;

        if(empty(message)) {
            this.classList.remove('active');
        } else {
            this.classList.add('active');
        }
    }
}

customElements.define('workout-text-event', WorkoutTextEvent);



class WorkoutName extends DataView {
    getDefaults() {
        return {
            prop: 'db:workout',
        };
    }
    getValue(propValue) {
        return propValue.meta.name;
    }
}

customElements.define('workout-name', WorkoutName);


class PowerTarget extends DataView {
    getDefaults() {
        return {
            prop: 'db:powerTarget',
        };
    }
    subs() {
        this._mode = db.mode || ControlMode.erg;
        this._power = db.powerTarget;
        this._resistance = db.resistanceTarget;
        this._slope = db.slopeTarget;
        xf.sub('db:mode', m => { this._mode = m || ControlMode.erg; this.render(); }, this.signal);
        xf.sub('db:powerTarget', v => { this._power = v; this.render(); }, this.signal);
        xf.sub('db:resistanceTarget', v => { this._resistance = v; this.render(); }, this.signal);
        xf.sub('db:slopeTarget', v => { this._slope = v; this.render(); }, this.signal);
        this.render();
    }
    render() {
        const mode = this._mode || ControlMode.erg;
        if(mode === ControlMode.resistance) {
            const v = Number(this._resistance);
            this.textContent = Number.isFinite(v) ? `${Math.round(v)}%` : '--';
        } else if(mode === ControlMode.sim) {
            const v = Number(this._slope);
            this.textContent = Number.isFinite(v) ? `${v > 0 ? '+' : ''}${v.toFixed(1)}%` : '--';
        } else {
            const v = Number(this._power);
            this.textContent = Number.isFinite(v) && v > 0 ? `${Math.round(v)}` : '--';
        }
    }
}

customElements.define('power-target', PowerTarget);

class PowerTargetFTP extends DataView {
    getDefaults() {
        return {
            prop: 'db:powerTarget',
        };
    }
    subs() {
        this.ftp = db.ftp || 200;
        this._mode = db.mode || ControlMode.erg;
        this.state = db.powerTarget;
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        xf.sub(`db:ftp`,       this.onFTP.bind(this), this.signal);
        xf.sub(`db:mode`,      m => { this._mode = m || ControlMode.erg; this.render(); }, this.signal);
        this.render();
    }
    onFTP(ftp) {
        this.ftp = ftp || 200;
        this.render();
    }
    toPercentage(state, ftp) {
        const denom = ftp > 0 ? ftp : 200;
        return Math.round((state * 100) / denom);
    }
    transform(state) {
        if(this._mode === ControlMode.resistance) return t('dv.res');
        if(this._mode === ControlMode.sim) return t('dv.slope');
        const v = Number(state);
        if(!Number.isFinite(v) || v <= 0) return '--';
        return `${this.toPercentage(v, this.ftp)}%`;
    }
}

customElements.define('power-target-ftp', PowerTargetFTP);

class CompanionGroup extends DataView {
    getDefaults() {
        return {
            prop: '',
            active: false,
        };
    }
    config() {
        this.$main = this.querySelector('.companion-main');
        this.$aux = this.querySelector('.companion-aux');
    }
    subs() {
        bindActivate(this, this.onPointerup.bind(this), this.signal);
    }
    onPointerup() {
        this.active = !this.active;
        this.render();
    }
    render() {
        if(this.active) {
            this.$main.classList.add('active');
            this.$aux.classList.add('active');
        } else {
            this.$main.classList.remove('active');
            this.$aux.classList.remove('active');
        }
    }
}

customElements.define('companion-group', CompanionGroup);

class ZStack extends HTMLElement {
    constructor() {
        super();
        this.items = [];
        this.activeIndex = 0;
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.$items = this.querySelectorAll('z-stack-item');
        this.key = this.dataset.key;
        this.persistance = exists(this.key) ? true : false;
        this.hasSwitchSub = exists(this.dataset.sub);
        const host = /** @type {HTMLElement} */ (this.closest('.tile') ?? this);

        if(this.$items.length > 1 && !this.hasSwitchSub) {
            if(!host.hasAttribute('role')) host.setAttribute('role', 'button');
            if(!host.hasAttribute('tabindex')) host.setAttribute('tabindex', '0');
            if(!host.hasAttribute('aria-label')) host.setAttribute('aria-label', t('dv.switchMetric'));
            let dots = this.querySelector('.z-stack__dots');
            if(!dots) {
                dots = document.createElement('span');
                dots.className = 'z-stack__dots';
                dots.setAttribute('aria-hidden', 'true');
                dots.innerHTML = Array.from({length: this.$items.length}, (_, i) =>
                    `<i class="z-stack__dot${i === this.activeIndex ? ' is-active' : ''}"></i>`).join('');
                this.append(dots);
            }
            this.$dots = dots.querySelectorAll('.z-stack__dot');
        }

        if(this.hasSwitchSub) {
            xf.sub(this.dataset.sub, this.onSwitch.bind(this), this.signal);
        } else {
            bindActivate(host, this.onSwitch.bind(this), this.signal);
        }

        if(this.persistance) {
            xf.sub(`db:sources`, this.onSources.bind(this), this.signal);
        }
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onSources(value) {
        const index = parseInt(value[this.key] ?? this.activeIndex);
        if(index === this.activeIndex) return;
        this.activeIndex = index;
        this.render();
    }
    onSwitch() {
        this.incrementActive();
        this.render();

        if(this.persistance) {
            this.backup();
        }
    }
    backup() {
        const update = {};
        update[this.key] = this.activeIndex;
        xf.dispatch(`sources`, update);
    }
    incrementActive() {
        this.activeIndex = (this.activeIndex + 1) % Math.max(this.$items.length, 1);
    }
    render() {
        this.$items.forEach(($item, i) => {
            if(equals(i, this.activeIndex)) {
                $item.classList.add('active');
            } else {
                $item.classList.remove('active');
            }
        });
        if(this.$dots) {
            this.$dots.forEach((dot, i) => dot.classList.toggle('is-active', equals(i, this.activeIndex)));
        }
    }
}

customElements.define('z-stack', ZStack);


class SlopeTarget extends DataView {
    getDefaults() {
        return {
            prop: 'db:slopeTarget',
        };
    }
    transform(state) {
        return state.toFixed(1);
    }
}

customElements.define('slope-target', SlopeTarget);


class PowerTargetControl extends DataView {
    postInit() {
        const self = this;
        this.state = 0;
    }
    setDefaults() {
        this.prop = 'db:powerTarget';
        this.selectors = {
            input: '#power-target-input',
            inc:   '#power-target-inc',
            dec:   '#power-target-dec',
        };
        this.effects = {
            inc: 'power-target-inc',
            dec: 'power-target-dec',
            set: 'power-target-set',
        };
        this.parse = parseInt;
    }
    config() {
        this.setDefaults();
        this.$input = document.querySelector(this.selectors.input);
        this.$inc   = document.querySelector(this.selectors.inc);
        this.$dec   = document.querySelector(this.selectors.dec);
    }
    subs() {
        this.$input.addEventListener('change', this.onChange.bind(this), this.signal);
        bindActivate(this.$inc, this.onInc.bind(this), this.signal);
        bindActivate(this.$dec, this.onDec.bind(this), this.signal);

        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    onInc(e) {
        xf.dispatch(`ui:${this.effects.inc}`);
    }
    onDec(e) {
        xf.dispatch(`ui:${this.effects.dec}`);
    }
    onChange(e) {
        this.state = this.parse(e.target.value);
        xf.dispatch(`ui:${this.effects.set}`, this.state);
    }
    render() {
        this.$input.value = this.transform(this.state);
    }
}

customElements.define('power-target-control', PowerTargetControl);


class ResistanceTargetControl extends PowerTargetControl {
    setDefaults() {
        this.prop = 'db:resistanceTarget';
        this.selectors = {
            input: '#resistance-target-input',
            inc:   '#resistance-target-inc',
            dec:   '#resistance-target-dec',
        };
        this.effects = {
            inc: 'resistance-target-inc',
            dec: 'resistance-target-dec',
            set: 'resistance-target-set',
        };
        this.parse = parseInt;
    }
}

customElements.define('resistance-target-control', ResistanceTargetControl);


class SlopeTargetControl extends PowerTargetControl {
    setDefaults() {
        this.prop = 'db:slopeTarget';
        this.selectors = {
            input: '#slope-target-input',
            inc:   '#slope-target-inc',
            dec:   '#slope-target-dec',
        };
        this.effects = {
            inc: 'slope-target-inc',
            dec: 'slope-target-dec',
            set: 'slope-target-set',
        };
        this.parse = parseFloat;
    }
    transform(state) {
        return (state).toFixed(1);
    }
}

customElements.define('slope-target-control', SlopeTargetControl);


class PowerValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:power',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('power-value', PowerValue);

class PowerAvg extends DataView {
    getDefaults() {
        return {
            prop: 'db:powerAvg',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        return Math.ceil(state);
    }
}

customElements.define('power-avg', PowerAvg);

class PowerLap extends DataView {
    getDefaults() {
        return {
            prop: 'db:powerLap',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        return Math.ceil(state);
    }
}

customElements.define('power-lap', PowerLap);

class KcalAvg extends DataView {
    getDefaults() {
        return {
            prop: 'db:kcal',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        return Math.round(state);
    }
}

customElements.define('kcal-avg', KcalAvg);

class VirtualGearValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:virtualGear',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    transform(state) {
        if(equals(state, 0)) return '--';
        return state;
    }
}

customElements.define('virtual-gear', VirtualGearValue);

class FuellingBurnedValue extends DataView {
    getDefaults() {
        return { prop: 'fuelling:state' };
    }
    getValue(state) {
        return state?.burnedGrams ?? 0;
    }
    transform(value) {
        return `${Math.round(Number(value) || 0)}g`;
    }
}

customElements.define('fuelling-burned', FuellingBurnedValue);

class FuellingIntakeValue extends DataView {
    getDefaults() {
        return { prop: 'fuelling:state' };
    }
    getValue(state) {
        return state?.intakeGrams ?? 0;
    }
    transform(value) {
        return `${Math.round(Number(value) || 0)}g`;
    }
}

customElements.define('fuelling-intake', FuellingIntakeValue);

class FuellingRateValue extends DataView {
    getDefaults() {
        return { prop: 'fuelling:state' };
    }
    getValue(state) {
        return state?.burnRateGh ?? 0;
    }
    transform(value) {
        return `${Math.round(Number(value) || 0)}`;
    }
}

customElements.define('fuelling-rate', FuellingRateValue);

class FuellingBandValue extends DataView {
    getDefaults() {
        return { prop: 'fuelling:state' };
    }
    getValue(state) {
        return state?.band ?? '0–30';
    }
    transform(value) {
        return String(value || '0–30');
    }
}

customElements.define('fuelling-band', FuellingBandValue);

function scale(value, max = 100) {
    return 100 * (value/max);
}

class InstantPowerGraph extends HTMLElement {
    constructor() {
        super();
        this.value       = this.defaults().value;
        this.metricValue = this.defaults().metricValue;
        this.scaleFactor = this.defaults().scaleFactor;
        this.barsCount   = this.defaults().barsCount;
        this.scaleMax    = this.setScaleMax();
        this.model       = {};
        this.postInit();
    }
    postInit() {
        this.model  = models.ftp;
        this.prop   = 'power';
        this.metric = 'ftp';
    }
    defaults () {
        return {
            value:       0,
            barsCount:   0,
            metricValue: 200,
            scaleFactor: 1.6,
        };
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.graphWidth = this.calcGraphWidth();

        xf.sub(`db:${this.prop}`, this.onUpdate.bind(this), this.signal);
        xf.sub(`db:${this.metric}`, this.onMetric.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    calcGraphWidth() {
        return this.getBoundingClientRect().width;
    }
    onUpdate(value) {
        this.value = value;
        this.render();
    }
    onMetric(value) {
        this.metricValue = value;
        this.setScaleMax();
    }
    setScaleMax() {
        this.scaleMax = this.metricValue * this.scaleFactor;
    }
    bar(zone = 'one', height = 80, width = 1) {
        return `<div class="graph-bar zone-${zone}" style="height: ${height}%; width: ${width}px;"></div>`;
    }
    shift() {
        this.removeChild(this.childNodes[0]);
    }
    render() {
        const zone = models.ftp.powerToZone(this.value, this.metricValue).name;
        const barHeight = scale(this.value, this.scaleMax);
        if(this.barsCount >= this.graphWidth) {
            this.shift();
        }
        this.insertAdjacentHTML('beforeend', this.bar(zone, barHeight, 1));
        this.barsCount += 1;
    }
}

customElements.define('instant-power-graph', InstantPowerGraph);


class SwitchGroup extends HTMLElement {
    constructor() {
        super();
        this.state = 0;
        this.postInit();
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.$switchList = this.querySelectorAll('.switch-item');
        this.config();

        xf.sub(`db:${this.prop}`, this.onState.bind(this), this.signal);
        bindActivate(this, this.onSwitch.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    eventOwner(e) {
        const path = e.composedPath();
        const pathLength = path.length;

        for(let i = 0; i < pathLength; i++) {
            if(exists(path[i].hasAttribute) &&
               path[i].hasAttribute('index')) {
                return path[i];
            }
        }

        return e.path[0];
    }
    onSwitch(e) {
        const element = this.eventOwner(e);

        if(exists(element.attributes.index)) {

            const id = parseInt(element.attributes.index.value) || 0;

            if(equals(id, this.state)) {
                return;
            } else {
                xf.dispatch(`${this.effect}`, id);
            }
        }
    }
    onState(state) {
        this.state = state;
        this.setSwitch(this.state);
        this.renderEffect(this.state);
    }
    setSwitch(state) {
        this.$switchList.forEach(function(s, i) {
            if(equals(i, state)) {
                s.classList.add('active');
            } else {
                s.classList.remove('active');
            }
        });
    }
    // overwrite the rest to augment behavior
    postInit() {
        this.prop = '';
    }
    config() {
    }
    renderEffect(state) {
        return state;
    }
}

class NavigationStack extends HTMLElement {
    constructor() {
        super();
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.tabs = {
            settings: {
                $view: document.querySelector(`#view--settings`),
                $link: document.querySelector(`#link--settings`),
                children: {
                    settings: {
                        $view: document.querySelector(`#view--settings-settings`),
                        $link: document.querySelector(`#link--settings-settings`),
                    },
                }
            },
            home: {
                $view: document.querySelector(`#view--home`),
                $link: document.querySelector(`#link--home`),
            },
            workouts: {
                $view: document.querySelector(`#view--workouts`),
                $link: document.querySelector(`#view--workouts`),

                children: {
                    workouts: {
                        $view: document.querySelector(`#view--workouts-workouts`),
                        $link: document.querySelector(`#link--workouts-workouts`),
                    },
                    editor: {
                        $view: document.querySelector(`#view--workouts-editor`),
                        $link: document.querySelector(`#link--workouts-editor`),
                    }
                }
            },
        };
        xf.sub(`action:nav`, this.onAction.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onAction(action) {
        console.log(action);

        if(action === 'settings') {
            this.switch('settings', this.tabs);
            return;
        }
        if(action === 'home') {
            this.switch('home', this.tabs);
            return;
        }
        if(action === 'workouts') {
            this.switch('workouts', this.tabs);
            return;
        }

        if(action === 'settings:settings') {
            this.switch('settings', this.tabs.settings.children);
            return;
        }

        if(action === 'workouts:workouts') {
            this.switch('workouts', this.tabs.workouts.children);
            return;
        }
        if(action === 'workouts:editor') {
            this.switch('editor', this.tabs.workouts.children);
            return;
        }
    }
    switch(target, elements) {
        // prevent potential content flash
        // by first removing and only after that adding .active
        // if there is no target element this is not an error,
        // it means all content should be 'non-active'
        for(let prop in elements) {
            if(!(target === prop)) {
                elements[prop].$view?.classList.remove('active');
                elements[prop].$link?.classList.remove('active');
            }
        }
        if(target) {
            elements[target]?.$view?.classList.add('active');
            elements[target]?.$link?.classList.add('active');
        }
    }
}

customElements.define('navigation-stack', NavigationStack);


// TODO:
// - use data-<prop name> properties instead of attributes
// - get them with this.dataset.<data name>
class ViewAction extends HTMLElement {
    constructor() {
        super();
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        const action = this.getAttribute('action');
        const topic = this.getAttribute('topic') ?? '';
        const on = this.getAttribute('on') ?? 'pointerup';
        const stopPropagation = this.hasAttribute('stoppropagation');

        if(action === undefined || action === '') {
            throw Error(`need to setup action attribute on view-action `, self);
        }

        const fire = (e) => {
            if(stopPropagation) {
                e.stopPropagation();
            }
            xf.dispatch(`action${topic}`, action);
            this.postAction();
        };
        if(on === 'pointerup') {
            bindActivate(this, fire, this.signal);
        } else {
            this.addEventListener(on, fire, this.signal);
        }
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    postAction() {
    }
}

customElements.define('view-action', ViewAction);


class BatteryLevel extends HTMLElement {
    constructor() {
        super();
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.for = this.getAttribute('for');
        this.$level = this.querySelector('.battery--level');

        xf.sub(`${this.for}:batteryLevel`, this.onUpdate.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onUpdate(level) {
        this.$level.style.width = `${level}%`;

        this.classList.remove('ok');
        this.classList.remove('low');
        this.classList.remove('critical');

        if(level < 11) {
            this.classList.add('critical');
            return;
        }
        if(level < 21) {
            this.classList.add('low');
            return;
        }
        this.classList.add('ok');
    }
}

customElements.define('battery-level', BatteryLevel);


class NavigationAction extends ViewAction {
    constructor() {
        super();
    }
    connectedCallback() {
        super.connectedCallback();
    }
    disconnectedCallback() {
        super.disconnectedCallback();
    }
    postAction() {
        // this.siblings = this.parentElement.querySelectorAll('navigation-action');
        // for(let sibling of this.siblings) {
        //     sibling.classList.remove('active');
        // }
        // this.classList.add('active');
    }
}

customElements.define('navigation-action', NavigationAction);


class ModalError extends HTMLElement {
    constructor() {
        super();
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.$dialog = this.querySelector(`dialog`);
        this.$dismissBtn = this.querySelector(`.dialog--dismiss--btn`);
        this.$message = this.querySelector(`.dialog--message`);

        xf.sub(`ui:modal:error:open`, this.onOpen.bind(this), this.signal);
        bindActivate(this.$dismissBtn, this.onClose.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onOpen(msg) {
        this.$dialog.showModal();
        this.$message.innerHTML = this.message(msg);
    }
    onClose(result) {
        this.$dialog.close();
    }
    message(msg) {
        if(msg === DialogMsg.noAuth) {
            return `Your session is over. You need to login again.`;
        };
        if(typeof msg === 'string') {
            return msg.split('<br>')
                .map(line => line.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'))
                .join('<br>');
        }
        return '';
    }
}

customElements.define('modal-error', ModalError);


class MeasurementUnit extends DataView {
    getDefaults() {
        return {
            state: models.measurement.default,
            prop: 'db:measurement',
        };
    }
    formatUnit(measurement = models.measurement.default) {
        if(measurement === 'imperial') {
            return `lbs`;
        } else {
            return `kg`;
        }
    }
    transform(state) {
        return this.formatUnit(state);
    }
}

customElements.define('measurement-unit', MeasurementUnit);

class ThemeValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:theme',
        };
    }
}

customElements.define('theme-value', ThemeValue);

class MeasurementValue extends DataView {
    getDefaults() {
        return {
            prop: 'db:measurement',
        };
    }
}

customElements.define('measurement-value', MeasurementValue);


class VirtualStateSource extends DataView {
    postInit() {
        this.sources = ['power', 'speed'];
        this.source  = 'power';
        this.effect  = 'sources';
        this.state   = { virtualState: 'power' };
    }
    getDefaults() {
        return {
            prop: 'db:sources',
            effect: 'sources'
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        bindActivate(this, this.onEffect.bind(this), this.signal);
    }
    onUpdate(value) {
        this.state = value.virtualState;
        this.render();
    }
    onEffect() {
        if(equals(this.state, 'power')) {
            xf.dispatch(`${this.effect}`, {virtualState: 'speed'});
        } else {
            xf.dispatch(`${this.effect}`, {virtualState: 'power'});
        }
    }
    render() {
        this.textContent = this.state;
    }
}

customElements.define('virtual-state-source', VirtualStateSource);


class AutoPause extends DataView {
    postInit() {
        this.effect  = 'sources';
        this.key     = 'autoPause';
        this.state   = false;
        this.values  = {on: {autoPause: true}, off: {autoPause: false}};
    }
    getDefaults() {
        return {
            prop: 'db:sources',
            effect: 'sources'
        };
    }
    subs() {
        this.classList.add('toggle-switch');
        this.setAttribute('role', 'switch');
        if(!this.hasAttribute('tabindex')) this.setAttribute('tabindex', '0');
        this.render();
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        bindActivate(this, this.onEffect.bind(this), this.signal);
    }
    onUpdate(value) {
        this.state = Boolean(value?.[this.key]);
        this.render();
    }
    onEffect() {
        if(equals(this.state, true)) {
            xf.dispatch(`${this.effect}`, this.values.off);
        } else {
            xf.dispatch(`${this.effect}`, this.values.on);
        }
    }
    render() {
        const on = Boolean(this.state && typeof this.state === 'object' ? this.state[this.key] : this.state);
        this.setAttribute('aria-checked', String(on));
        this.classList.toggle('is-on', on);
        this.textContent = on ? t('dv.on') : t('dv.off');
    }
}

customElements.define('auto-pause', AutoPause);

class AutoStart extends AutoPause {
    postInit() {
        this.effect  = 'sources';
        this.key     = 'autoStart';
        this.state   = true;
        this.values  = {on: {autoStart: true}, off: {autoStart: false}};
    }
}

customElements.define('auto-start', AutoStart);

const THEME_COLORS = {
    default:  {dark: '#101112', light: '#F4F5F6', outdoor: '#E9EBED'},
    slate:    {dark: '#151B23', light: '#ECEFF3', outdoor: '#E6EBF0'},
    abricot:  {dark: '#17120F', light: '#FAF7F2', outdoor: '#F2ECE4'},
    carbon:   {dark: '#090A0B', light: '#F0F3F0', outdoor: '#EAEFEA'},
    forest:   {dark: '#0D1411', light: '#EFF5F2', outdoor: '#E6EFEA'},
    cobalt:   {dark: '#0E1019', light: '#F0F2FA', outdoor: '#E8ECF6'},
    crimson:  {dark: '#130F11', light: '#F7F2F3', outdoor: '#F2E9EB'},
    sunburst: {dark: '#120F0B', light: '#F5EFE6', outdoor: '#F5EFE6'},
    glacier:  {dark: '#0A1017', light: '#E6EFF8', outdoor: '#E6EFF8'},
};
const OUTDOOR_BG = '#E9EBED';
const PALETTES = ['slate', 'abricot', 'carbon', 'forest', 'cobalt', 'crimson', 'sunburst', 'glacier', 'material'];

function effectiveColorMode(themeMode) {
    if(equals(themeMode, 'WHITE') || equals(themeMode, 'OUTDOOR')) return 'light';
    if(equals(themeMode, 'AUTO')) {
        const prefersLight = typeof window !== 'undefined' &&
            typeof window.matchMedia === 'function' &&
            window.matchMedia('(prefers-color-scheme: light)').matches;
        return prefersLight ? 'light' : 'dark';
    }
    return 'dark';
}

function currentThemeMode() {
    if(typeof document === 'undefined' || !document.body) return 'DARK';
    if(document.body.classList.contains('white-theme')) return 'WHITE';
    if(document.body.classList.contains('outdoor-theme')) return 'OUTDOOR';
    if(document.body.classList.contains('auto-theme')) return 'AUTO';
    return 'DARK';
}

function syncThemeSurface(themeMode = currentThemeMode(), palette = undefined, seed = undefined) {
    if(typeof document === 'undefined' || !document.body) return;
    const rawPalette = palette ?? document.body.dataset.palette ?? 'default';
    const activePalette = PALETTES.includes(rawPalette) ? rawPalette : 'default';
    const mode = effectiveColorMode(themeMode);
    let color = THEME_COLORS.default[mode];

    if(equals(themeMode, 'OUTDOOR')) {
        // outdoor uses each palette's AAA high-contrast surface (falling back to OUTDOOR_BG for Material You)
        clearMaterialTheme(document.body);
        color = THEME_COLORS[activePalette]?.outdoor ?? OUTDOOR_BG;
    } else if(activePalette === 'material') {
        const activeSeed = normalizeSeed(seed ?? models.materialSeed.state ?? models.materialSeed.default);
        const tokens = applyMaterialTheme(activeSeed, mode === 'dark', document.body);
        document.body.setAttribute('data-palette', 'material');
        color = tokens['--bg'];
    } else {
        clearMaterialTheme(document.body);
        color = THEME_COLORS[activePalette][mode];
    }

    const meta = document.querySelector('meta[name="theme-color"]');
    if(meta) meta.setAttribute('content', color);

    if(typeof window !== 'undefined' && typeof CustomEvent === 'function') {
        window.dispatchEvent(new CustomEvent('theme:changed', {
            detail: {mode, bg: color, palette: activePalette},
        }));
    }
}

function updateThemeColor(themeMode = currentThemeMode(), palette = undefined) {
    syncThemeSurface(themeMode, palette);
}

function applyThemeMode(themeMode) {
    if(typeof document === 'undefined' || !document.body) return;
    document.body.classList.remove('dark-theme', 'white-theme', 'outdoor-theme', 'auto-theme');
    document.body.classList.add(equals(themeMode, 'DARK') ? 'dark-theme' : equals(themeMode, 'WHITE') ? 'white-theme' : equals(themeMode, 'OUTDOOR') ? 'outdoor-theme' : 'auto-theme');
    syncThemeSurface(themeMode);
}

function applyPalette(palette) {
    if(typeof document === 'undefined' || !document.body) return;
    if(PALETTES.includes(palette)) {
        document.body.dataset.palette = palette;
    } else {
        delete document.body.dataset.palette;
    }
    syncThemeSurface(currentThemeMode(), palette);
}

function applyMapStyle(style) {
    if(typeof document === 'undefined' || !document.body) return;
    if(style && style !== 'standard' && models.mapStyle.isValid(style)) {
        document.body.dataset.mapStyle = style;
    } else {
        delete document.body.dataset.mapStyle;
    }
}

function applyMapApiKey(key) {
    if(typeof document === 'undefined' || !document.body) return;
    if(key) document.body.dataset.mapApiKey = key;
    else delete document.body.dataset.mapApiKey;
}

function applyMapTileUrl(url) {
    if(typeof document === 'undefined' || !document.body) return;
    if(url) document.body.dataset.mapTileUrl = url;
    else delete document.body.dataset.mapTileUrl;
}

if(typeof window !== 'undefined') {
    xf.sub('db:palette', applyPalette);
    xf.sub('db:materialSeed', seed => {
        if(document.body?.dataset?.palette === 'material') {
            syncThemeSurface(currentThemeMode(), 'material', seed);
        }
    });
    xf.sub('db:mapStyle', applyMapStyle);
    xf.sub('db:mapApiKey', applyMapApiKey);
    xf.sub('db:mapTileUrl', applyMapTileUrl);
    xf.sub('db:sources', s => { if(s?.theme) applyThemeMode(s.theme); });
    if(typeof window.matchMedia === 'function') {
        const mq = window.matchMedia('(prefers-color-scheme: light)');
        mq.addEventListener?.('change', () => syncThemeSurface());
    }
}

class Theme extends DataView {
    postInit() {
        this.effect  = 'sources';
        this.state   = 'DARK';
    }
    getDefaults() {
        return {
            prop: 'db:sources',
            effect: 'sources'
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        bindActivate(this, this.onEffect.bind(this), this.signal);
    }
    onUpdate(value) {
        this.state = value.theme;
        this.render();
    }
    onEffect() {
        if(equals(this.state, 'DARK')) {
            xf.dispatch(`${this.effect}`, {theme: 'WHITE'});
        }else if (equals(this.state, 'WHITE')) {
            xf.dispatch(`${this.effect}`, {theme: 'OUTDOOR'});
        }else if (equals(this.state, 'OUTDOOR')) {
            xf.dispatch(`${this.effect}`, {theme: 'AUTO'});
        } else {
            xf.dispatch(`${this.effect}`, {theme: 'DARK'});
        }
    }
    render() {
        this.textContent = equals(this.state, 'DARK') ? 'DARK' : equals(this.state, 'WHITE') ? 'WHITE' : equals(this.state, 'OUTDOOR') ? 'OUTDOOR' : 'AUTO';
        applyThemeMode(this.state);
    }
}

customElements.define('theme-layout', Theme);

class PaletteLayout extends DataView {
    postInit() {
        this.state = models.palette.default;
    }
    getDefaults() {
        return {
            prop: 'db:palette',
        };
    }
    subs() {
        this.state = models.palette.state || models.palette.default;
        this.render();
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        bindActivate(this, this.onEffect.bind(this), this.signal);
    }
    onUpdate(value) {
        this.state = models.palette.isValid(value) ? value : models.palette.default;
        this.render();
    }
    onEffect() {
        xf.dispatch('ui:palette-switch');
    }
    render() {
        this.textContent = models.palette.label(this.state);
        applyPalette(this.state);
    }
}

customElements.define('palette-layout', PaletteLayout);

class MaterialSeedControl extends HTMLElement {
    connectedCallback() {
        if(!this.$picker) {
            this.innerHTML = `
                <div class="list--row--inner option list-row material-seed__row">
                    <div class="option--name" data-i18n="dv.themeColor">${t('dv.themeColor')}</div>
                    <div class="material-seed__controls cluster">
                        <input type="color" class="material-seed__picker" aria-label="${t('dv.seed')}" title="${t('dv.pickSeed')}" data-i18n-aria="dv.seed" data-i18n-title="dv.pickSeed">
                        <button type="button" class="btn btn--secondary material-seed__wall" data-i18n="dv.wallpaper">${t('dv.wallpaper')}</button>
                        <input type="file" class="material-seed__file" accept="image/*" hidden>
                    </div>
                </div>`;
            this.$picker = this.querySelector('.material-seed__picker');
            this.$wall   = this.querySelector('.material-seed__wall');
            this.$file   = this.querySelector('.material-seed__file');
        }
        this._abort?.abort();
        this._abort = new AbortController();
        const signal = {signal: this._abort.signal};

        const syncVisible = pal => {
            this.hidden = pal !== 'material';
        };
        const syncSeed = seed => {
            if(this.$picker) this.$picker.value = normalizeSeed(seed);
        };

        syncVisible(models.palette.state || models.palette.default);
        syncSeed(models.materialSeed.state || models.materialSeed.default);

        xf.sub('db:palette', syncVisible, signal);
        xf.sub('db:materialSeed', syncSeed, signal);

        this.$picker.addEventListener('input', () => {
            xf.dispatch('ui:materialSeed-set', this.$picker.value);
        }, signal);
        this.$wall.addEventListener('click', () => {
            this.$file.value = '';
            this.$file.click();
        }, signal);
        this.$file.addEventListener('change', async () => {
            const file = this.$file.files?.[0];
            if(!file) return;
            try {
                const seed = await extractSeedFromFile(file);
                xf.dispatch('ui:materialSeed-set', seed);
            } catch(_) {
                showToast({text: 'Could not read colors from that image.', tone: 'warn'});
            }
        }, signal);
    }

    disconnectedCallback() {
        this._abort?.abort();
        this._abort = null;
    }
}

customElements.define('material-seed-control', MaterialSeedControl);

class MapStyleLayout extends HTMLElement {
    connectedCallback() {
        if(!this.$select) {
            this.innerHTML = `<select class="input map-style__select" aria-label="Map style">${
                models.mapStyle.values
                    .map(v => `<option value="${v}">${models.mapStyle.label(v)}</option>`)
                    .join('')
            }</select>`;
            this.$select = this.querySelector('select');
        }
        this._abort?.abort();
        this._abort = new AbortController();
        const signal = {signal: this._abort.signal};

        const sync = val => {
            const style = models.mapStyle.isValid(val) ? val : models.mapStyle.default;
            if(this.$select) this.$select.value = style;
            applyMapStyle(style);
        };
        sync(models.mapStyle.state || models.mapStyle.default);
        xf.sub('db:mapStyle', sync, signal);
        this.$select.addEventListener('change', () => {
            xf.dispatch('ui:mapStyle-set', this.$select.value);
        }, signal);
    }
    disconnectedCallback() {
        this._abort?.abort();
        this._abort = null;
    }
}

customElements.define('map-style-layout', MapStyleLayout);

// Map colours: as the app (light maps with a light theme), or always light, or always dark.
const mapTone = LocalStorageItem({key: 'mapTone', fallback: 'auto', isValid: (/** @type {unknown} */ v) => v === 'auto' || v === 'light' || v === 'dark'});
/** @param {string} tone */
function applyMapTone(tone) {
    if(typeof document === 'undefined' || !document.body) return;
    if(tone === 'light' || tone === 'dark') document.body.dataset.mapTone = tone;
    else delete document.body.dataset.mapTone;
}
const readMapTone = () => { try { return String(mapTone.get() ?? 'auto'); } catch { return 'auto'; } };
if(typeof window !== 'undefined') {
    applyMapTone(readMapTone());
    // another rider: their own choice
    window.addEventListener('riders:changed', () => applyMapTone(readMapTone()));
}

class MapToneSelect extends HTMLElement {
    connectedCallback() {
        const tone = readMapTone();
        this.innerHTML = `<select class="input map-style__select" aria-label="${t('settings.mapTone')}">${['auto', 'light', 'dark']
            .map(v => `<option value="${v}"${v === tone ? ' selected' : ''}>${t(`settings.mapTone.${v}`)}</option>`).join('')}</select>`;
        this.querySelector('select')?.addEventListener('change', e => {
            const v = /** @type {HTMLSelectElement} */ (e.target).value;
            try { mapTone.set(v); } catch { /* kept for now only */ }
            applyMapTone(v);
        });
    }
}

customElements.define('map-tone-select', MapToneSelect);

class MapProviderConfig extends HTMLElement {
    connectedCallback() {
        if(!this.$key) {
            this.innerHTML = `
                <div class="list--row--inner map-config__fields">
                    <label class="map-config__field" data-mc-url>
                        <span>Custom tile URL (use {z}, {x}, {y}, optional {key})</span>
                        <input type="url" class="input" data-mc-url-input placeholder="https://tile.example.com/{z}/{x}/{y}.png?apikey={key}" autocomplete="off" spellcheck="false">
                    </label>
                    <label class="map-config__field" data-mc-key>
                        <span data-mc-key-label>API key</span>
                        <input type="text" class="input" data-mc-key-input placeholder="Paste provider API key" autocomplete="off" spellcheck="false">
                    </label>
                </div>`;
            this.$urlWrap = this.querySelector('[data-mc-url]');
            this.$url     = this.querySelector('[data-mc-url-input]');
            this.$keyWrap = this.querySelector('[data-mc-key]');
            this.$key     = this.querySelector('[data-mc-key-input]');
            this.$keyLabel = this.querySelector('[data-mc-key-label]');
        }
        this._abort?.abort();
        this._abort = new AbortController();
        const signal = {signal: this._abort.signal};

        /** the style whose key the field shows: each provider keeps its own */
        let shownStyle = models.mapStyle.state || models.mapStyle.default;
        const showKey = () => {
            if(this.$key && document.activeElement !== this.$key) this.$key.value = mapKeyFor(models.mapApiKey.state, shownStyle);
        };
        const syncStyle = style => {
            shownStyle = style;
            const name = {maptiler: 'MapTiler', mapy: 'Mapy', thunderforest: 'Thunderforest'}[style];
            if(this.$keyLabel) this.$keyLabel.textContent = name ? `${name} API key` : 'API key';
            showKey();
            const needsKey = style === 'mapy' || style === 'thunderforest' || style === 'maptiler' || style === 'custom';
            const needsUrl = style === 'custom';
            this.hidden = !needsKey && !needsUrl;
            if(this.$urlWrap) this.$urlWrap.hidden = !needsUrl;
            if(this.$keyWrap) this.$keyWrap.hidden = !needsKey;
        };
        const syncKey = key => {
            showKey();
            applyMapApiKey(key || '');
        };
        const syncUrl = url => {
            if(this.$url && document.activeElement !== this.$url) this.$url.value = url || '';
            applyMapTileUrl(url || '');
        };

        syncStyle(models.mapStyle.state || models.mapStyle.default);
        syncKey(models.mapApiKey.state || '');
        syncUrl(models.mapTileUrl.state || '');

        xf.sub('db:mapStyle', syncStyle, signal);
        xf.sub('db:mapApiKey', syncKey, signal);
        xf.sub('db:mapTileUrl', syncUrl, signal);

        this.$key.addEventListener('change', () => xf.dispatch('ui:mapApiKey-set', withMapKey(models.mapApiKey.state, shownStyle, this.$key.value)), signal);
        this.$url.addEventListener('change', () => xf.dispatch('ui:mapTileUrl-set', this.$url.value), signal);
    }
    disconnectedCallback() {
        this._abort?.abort();
        this._abort = null;
    }
}

customElements.define('map-provider-config', MapProviderConfig);

class SoundControl extends DataView {
    postInit() {
        this.volume = 100;
        this.selectors = {
            mute:    '#sound--mute',
            down:    '#sound--down',
            up:      '#sound--up',
            volume:  '#sound--volume',
        };
    }
    getDefaults() {
        return { prop: 'db:volume', };
    }
    config() {
        this.$mute   = this.querySelector(this.selectors.mute);
        this.$down   = this.querySelector(this.selectors.down);
        this.$up     = this.querySelector(this.selectors.up);
        this.$volume = this.querySelector(this.selectors.volume);
    }
    subs() {
        bindActivate(this.$mute, this.onMute.bind(this), this.signal);
        bindActivate(this.$down, this.onDown.bind(this), this.signal);
        bindActivate(this.$up, this.onUp.bind(this), this.signal);
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
    }
    onMute() {
        xf.dispatch(`ui:volume-mute`);
    }
    onDown() {
        xf.dispatch(`ui:volume-down`);
    }
    onUp() {
        xf.dispatch(`ui:volume-up`);
    }
    render() {
        this.$volume.textContent = `${this.state}%`;
    }
}

customElements.define('sound-control', SoundControl);

class PowerMatchToggle extends DataView {
    postInit() {
        this.effect = 'sources';
        this.key    = 'powerMatch';
        this.state  = false;
    }
    getDefaults() {
        return {
            prop: 'db:sources',
            effect: 'sources',
        };
    }
    subs() {
        this.classList.add('toggle-switch');
        this.setAttribute('role', 'switch');
        if(!this.hasAttribute('tabindex')) this.setAttribute('tabindex', '0');
        this.render();
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        bindActivate(this, this.onEffect.bind(this), this.signal);
    }
    onUpdate(value) {
        this.state = Boolean(value?.[this.key]);
        this.render();
    }
    onEffect() {
        xf.dispatch(`${this.effect}`, { powerMatch: !this.state });
    }
    render() {
        const on = Boolean(this.state);
        this.setAttribute('aria-checked', String(on));
        this.classList.toggle('is-on', on);
        this.textContent = on ? t('dv.on') : t('dv.off');
    }
}

customElements.define('power-match', PowerMatchToggle);

class FuellingReminderToggle extends DataView {
    postInit() {
        this.effect = 'sources';
        this.key    = 'fuellingReminder';
        this.state  = 0;
    }
    getDefaults() {
        return {
            prop: 'db:sources',
            effect: 'sources',
        };
    }
    subs() {
        xf.sub(`${this.prop}`, this.onUpdate.bind(this), this.signal);
        bindActivate(this, this.onEffect.bind(this), this.signal);
    }
    onUpdate(value) {
        this.state = Number(value?.[this.key]) || 0;
        this.render();
    }
    onEffect() {
        xf.dispatch(`${this.effect}`, { fuellingReminder: nextReminderSetting(this.state) });
    }
    render() {
        this.textContent = formatReminderSetting(this.state);
    }
}

customElements.define('fuelling-reminder', FuellingReminderToggle);

// Smart Trainer card: spin-down reminder for the connected trainer. Hidden
// while no trainer is connected; state comes from `spin-down:state`.
class SpinDownPanel extends HTMLElement {
    connectedCallback() {
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        xf.sub('spin-down:state', state => this.render(state), signal);
        this.addEventListener('click', e => {
            const action = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-action]')?.getAttribute('data-action');
            if(action === 'every') xf.dispatch('ui:spinDownEvery');
            if(action === 'done') xf.dispatch('ui:spinDownDone');
        }, signal);
    }
    disconnectedCallback() {
        this.abortController?.abort();
    }
    render(state) {
        const entry = state?.trainer ? state.entry : null;
        this.hidden = !entry;
        if(!entry) {
            this.replaceChildren();
            return;
        }
        this.innerHTML = `
            <div class="option list-row">
                <div class="option--name">${t('dv.spinReminder')}</div>
                <button type="button" class="option--value btn btn--secondary" data-action="every">${formatSpinDownSetting(entry.every)}</button>
            </div>
            <div class="option list-row">
                <div class="option--name">${t('dv.lastSpin')} <span class="option--hint">${formatSpinDownStatus(entry)}</span></div>
                <button type="button" class="option--value btn btn--secondary" data-action="done">${t('dv.spinDone')}</button>
            </div>`;
    }
}

customElements.define('spin-down-panel', SpinDownPanel);

// Settings → Ride & Trainer: voice coach chattiness, tone, engine, Gemini BYOK key and voice.
class VoiceCoachSettings extends HTMLElement {
    connectedCallback() {
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        this.speech = createLocalSpeech();
        this.sources = {};
        this._lastEngine = null;
        this.render();
        xf.sub('db:sources', s => { if(s) { this.sources = s; this.update(); } }, signal);
        this.speech.onVoicesChanged(() => this.fillVoices());
        // the rider's language: its voices first, and the names of chattiness and tone
        signal.signal.addEventListener('abort', onLocaleChange(() => this.fillVoices()));
        this.addEventListener('click', e => {
            const action = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-action]')?.getAttribute('data-action');
            if(action === 'chattiness') {
                xf.dispatch('sources', {coachChattiness: (cleanChattiness(this.sources.coachChattiness ?? 0) + 1) % CHATTINESS.length});
            }
            if(action === 'tone') {
                xf.dispatch('sources', {coachTone: (cleanTone(this.sources.coachTone ?? 3) % TONES.length) + 1});
            }
            if(action === 'engine') {
                const next = this.sources.coachEngine === 'gemini' ? 'device' : 'gemini';
                xf.dispatch('sources', {coachEngine: next, coachVoice: ''});
            }
            if(action === 'preview') xf.dispatch('ui:coachPreview');
        }, signal);
        this.addEventListener('change', e => {
            const target = /** @type {HTMLSelectElement | HTMLInputElement} */ (e.target);
            if(target?.matches?.('[data-action=voice]')) xf.dispatch('sources', {coachVoice: target.value});
            if(target?.matches?.('[data-action=gemini-key]')) xf.dispatch('sources', {coachGeminiKey: target.value.trim()});
        }, signal);
    }
    disconnectedCallback() {
        this.abortController?.abort();
    }
    render() {
        const localSupported = this.speech.available();
        const hasFetch = typeof globalThis.fetch === 'function';
        const supported = localSupported || hasFetch;
        this.innerHTML = `
            <div class="list--row--outer">
                <div class="list--row--inner option list-row">
                    <div class="option--name" data-i18n="settings.voiceCoach">${t('settings.voiceCoach')}</div>
                    <button type="button" class="option--value btn btn--secondary" data-action="chattiness" ${supported ? '' : 'disabled'}>${esc(chattinessLabel(0))}</button>
                </div>
            </div>
            <div class="list--row--outer voice-coach--detail">
                <div class="list--row--inner option list-row">
                    <div class="option--name" data-i18n="settings.coachTone">${t('settings.coachTone')}</div>
                    <button type="button" class="option--value btn btn--secondary" data-action="tone">${esc(toneLabel(3))}</button>
                </div>
            </div>
            <div class="list--row--outer voice-coach--detail">
                <div class="list--row--inner option list-row">
                    <div class="option--name" data-i18n="settings.coachEngine">${t('settings.coachEngine')}</div>
                    <button type="button" class="option--value btn btn--secondary" data-action="engine">${esc(t('settings.coachEngineDevice'))}</button>
                </div>
            </div>
            <div class="list--row--outer voice-coach--detail voice-coach--gemini" hidden>
                <div class="list--row--inner voice-coach__key-fields">
                    <label class="option--name" data-i18n="settings.coachGeminiKey">${t('settings.coachGeminiKey')}</label>
                    <input type="password" class="input" data-action="gemini-key" placeholder="AIza..." autocomplete="off" spellcheck="false" aria-label="${esc(t('settings.coachGeminiKey'))}">
                    <p class="card__note" data-i18n="settings.coachGeminiKeyHint">${t('settings.coachGeminiKeyHint')}</p>
                </div>
            </div>
            <div class="list--row--outer voice-coach--detail">
                <div class="list--row--inner option list-row">
                    <div class="option--name" data-i18n="settings.coachVoice">${t('settings.coachVoice')}</div>
                    <div class="voice-coach__voice">
                        <select class="input voice-coach__select" data-action="voice" data-i18n-aria="settings.coachVoice" aria-label="${t('settings.coachVoice')}"></select>
                        <button type="button" class="btn btn--secondary" data-action="preview" data-i18n="settings.coachPreview">${t('settings.coachPreview')}</button>
                    </div>
                </div>
            </div>
            ${supported ? '' : `<p class="card__note" data-i18n="settings.noSpeech">${t('settings.noSpeech')}</p>`}`;
        this.fillVoices();
    }
    fillVoices() {
        const select = /** @type {HTMLSelectElement | null} */ (this.querySelector('[data-action=voice]'));
        if(!select) return;
        const engine = this.sources?.coachEngine === 'gemini' ? 'gemini' : 'device';
        this._lastEngine = engine;
        const voices = engine === 'gemini' ? GEMINI_VOICES : this.speech.voices();
        const defaultLabel = engine === 'gemini' ? 'Kore (default)' : t('settings.deviceDefault');
        select.innerHTML = `<option value="">${esc(defaultLabel)}</option>${voices.map(v =>
            `<option value="${esc(v.id)}">${esc(v.name)}${v.lang && engine !== 'gemini' ? ` (${esc(v.lang)})` : ''}</option>`).join('')}`;
        this.update();
    }
    update() {
        const s = this.sources ?? {};
        const chattiness = cleanChattiness(s.coachChattiness ?? 0);
        const engine = s.coachEngine === 'gemini' ? 'gemini' : 'device';
        if(this._lastEngine !== engine) {
            this.fillVoices();
            return;
        }
        const chat = this.querySelector('[data-action=chattiness]');
        if(chat) chat.textContent = chattinessLabel(chattiness);
        const tone = this.querySelector('[data-action=tone]');
        if(tone) tone.textContent = toneLabel(s.coachTone ?? 3);
        const engBtn = this.querySelector('[data-action=engine]');
        if(engBtn) engBtn.textContent = engine === 'gemini' ? t('settings.coachEngineGemini') : t('settings.coachEngineDevice');
        for(const row of this.querySelectorAll('.voice-coach--detail')) {
            const el = /** @type {HTMLElement} */ (row);
            el.hidden = chattiness === 0 || (el.classList.contains('voice-coach--gemini') && engine !== 'gemini');
        }
        const keyInput = /** @type {HTMLInputElement | null} */ (this.querySelector('[data-action=gemini-key]'));
        if(keyInput && document.activeElement !== keyInput) {
            keyInput.value = typeof s.coachGeminiKey === 'string' ? s.coachGeminiKey : '';
        }
        const select = /** @type {HTMLSelectElement | null} */ (this.querySelector('[data-action=voice]'));
        if(select) select.value = typeof s.coachVoice === 'string' && [...select.options].some(o => o.value === s.coachVoice) ? s.coachVoice : '';
    }
}

customElements.define('voice-coach-settings', VoiceCoachSettings);

const COMPAT_DISMISSED = 'daft:compat-dismissed';
const BLE_RELEVANT_PAGES = new Set(['home', 'settings']);

class CompatibilityCheck extends HTMLElement {
    constructor() {
        super();
        this.activePage = null;
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.addEventListener('click', e => {
            if(e.target instanceof Element && e.target.closest('[data-compat-dismiss]')) {
                try { sessionStorage.setItem(COMPAT_DISMISSED, '1'); } catch(_) {}
                this.hide();
            }
        }, this.signal);

        xf.sub('db:page', p => {
            this.activePage = typeof p === 'string' ? p : p?.page ?? null;
            this.syncVisibility();
        }, this.signal);
        window.addEventListener('riders:changed', () => this.syncVisibility(), this.signal);

        // after the platform's patch: the Android app's Bluetooth arrives with it
        startPlatform().then(() => {
            if(self.isConnected && !self.compatible()) self.show();
        });
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    problem() {
        return compatibilityProblem({
            secure: window.isSecureContext,
            bluetooth: 'bluetooth' in navigator,
            host: location.host,
            userAgent: navigator.userAgent,
        });
    }
    compatible() {
        return this.problem() === null;
    }
    isDismissed() {
        try { return sessionStorage.getItem(COMPAT_DISMISSED) === '1'; } catch(_) { return false; }
    }
    shouldShowOnPage() {
        if(this.isDismissed()) return false;
        const pages = document.querySelectorAll('.page[page]');
        if(pages.length === 0) return true; // standalone mount (e.g. unit tests)
        const current = this.activePage ?? document.querySelector('.page.active')?.getAttribute('page') ?? 'home';
        return BLE_RELEVANT_PAGES.has(current);
    }
    syncVisibility() {
        if(this.compatible()) { this.hide(); return; }
        if(this.shouldShowOnPage()) {
            if(!this.querySelector('#compatibility--cont')) this.show();
            else this.hidden = false;
        } else {
            this.hide();
        }
    }
    show() {
        const problem = this.problem();
        if(!problem) return;
        if(!this.shouldShowOnPage()) {
            this.hide();
            return;
        }
        this.hidden = false;
        this.innerHTML =
        `<div id="compatibility--cont" data-kind="${problem.kind}" role="status">
             <p>${esc(problem.text)}</p>
             <button type="button" class="compat-dismiss btn btn--icon" data-compat-dismiss aria-label="${esc(t('dv.dismissBt'))}" title="${esc(t('dv.dismiss'))}">×</button>
         </div>`;
    }
    hide() {
        this.innerHTML = '';
        this.hidden = true;
    }
}


customElements.define('compatibility-check', CompatibilityCheck);

export {
    bindActivate,
    DataView,

    TimerTime,
    IntervalTime,
    CadenceValue,
    CadenceLapValue,
    CadenceAvgValue,
    CadenceTarget,
    CadenceGroup,
    SpeedValue,
    DistanceValue,
    HeartRateValue,
    HeartRateLapValue,
    HeartRateAvgValue,
    SmO2Value,
    THbValue,
    PowerAvg,
    PowerValue,
    MeasurementUnit,
    ThemeValue,
    MeasurementValue,
    PaletteLayout,
    applyPalette,
    applyThemeMode,
    updateThemeColor,

    SlopeTarget,
    PowerTarget,

    WorkoutName,

    InstantPowerGraph,

    SwitchGroup,


    NavigationStack,
    ViewAction,
    BatteryLevel,

}
