// @ts-check
//
// The sensors: their names and icons, from the icon sprite (src/icons).
//

import { t } from '../i18n/index.js';

// names in the rider's language (sensor.<key>)
const SENSORS = {
    'ble:controllable':       {get name() { return t('sensor.trainer'); }},
    'ble:heartRateMonitor':   {get name() { return t('sensor.hr'); }},
    'ant:hrm':                {get name() { return t('sensor.hrAnt'); }},
    'ble:powerMeter':         {get name() { return t('sensor.power'); }},
    'ble:speedCadenceSensor': {get name() { return t('sensor.speedCadence'); }},
    'ble:smo2':               {get name() { return t('sensor.smo2'); }},
    'ble:coreTemp':           {get name() { return t('sensor.coreTemp'); }},
    'ble:openBikeControl':    {get name() { return t('sensor.bikeControls'); }},
    'gps':                    {get name() { return t('sensor.gps'); }},
};

// sprite icons (Material Symbols Rounded; the trainer is DAFT.fit's own glyph, src/icons/brand)
const ICONS = {
    'ble:controllable': 'trainer',
    'ble:heartRateMonitor': 'ecg_heart',
    'ant:hrm': 'ecg_heart',
    'ble:powerMeter': 'bolt',
    'ble:speedCadenceSensor': 'speed',
    'ble:smo2': 'spo2',
    'ble:coreTemp': 'device_thermostat',
    'ble:openBikeControl': 'sports_esports',
    'gps': 'location_on',
};

// the sensors that show in the header only while in use
const EXTRA = ['ant:hrm', 'ble:powerMeter', 'ble:speedCadenceSensor', 'ble:smo2', 'ble:coreTemp', 'ble:openBikeControl', 'gps'];

function icon(id, cls = 'hdr-icon__svg') {
    const trainer = id === 'ble:controllable' ? ` ${cls}--trainer` : '';
    return `<svg class="${cls}${trainer}" aria-hidden="true"><use href="#icon-${ICONS[id] ?? 'sensors'}"></use></svg>`;
}

export { SENSORS, EXTRA, icon };
