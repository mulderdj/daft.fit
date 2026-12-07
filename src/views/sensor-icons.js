// @ts-check
//
// The sensors: their names and icons, from the icon sprite (src/icons).
//

const SENSORS = {
    'ble:controllable':       {name: 'Trainer'},
    'ble:heartRateMonitor':   {name: 'Heart rate'},
    'ant:hrm':                {name: 'Heart rate (ANT+)'},
    'ble:powerMeter':         {name: 'Power meter'},
    'ble:speedCadenceSensor': {name: 'Speed / cadence'},
    'ble:smo2':               {name: 'Moxy (SmO₂)'},
    'ble:coreTemp':           {name: 'Core temperature'},
    'ble:openBikeControl':    {name: 'Bike controls'},
    'gps':                    {name: 'GPS'},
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
