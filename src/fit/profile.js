// @ts-check
//
// The part of the FIT protocol Soigneur reads and writes: base types, the
// messages and fields it uses, and the enum values those fields take.
// Messages or fields not listed here are still read (named message_<n> /
// field_<n>, raw values); listing them only adds names, units and scaling.
//
// field: [number, name, type, scale?, offset?]
//   type: a base type name (uint16, string, …), 'date_time' (seconds since
//   the FIT epoch, as uint32), or an enum type name from TYPES (stored as its
//   base type, read and written as its value's name)
//

// seconds between the Unix epoch and the FIT epoch, 1989-12-31T00:00:00Z
const FIT_EPOCH_S = 631065600;
const FIT_EPOCH_MS = FIT_EPOCH_S * 1000;

/** @typedef {{id: number, size: number, invalid: number | bigint | null, signed?: boolean, float?: boolean, z?: boolean, big?: boolean}} BaseType */
/** @type {Record<string, BaseType>} */
const BASE = {
    enum:    {id: 0x00, size: 1, invalid: 0xFF},
    sint8:   {id: 0x01, size: 1, invalid: 0x7F, signed: true},
    uint8:   {id: 0x02, size: 1, invalid: 0xFF},
    sint16:  {id: 0x83, size: 2, invalid: 0x7FFF, signed: true},
    uint16:  {id: 0x84, size: 2, invalid: 0xFFFF},
    sint32:  {id: 0x85, size: 4, invalid: 0x7FFFFFFF, signed: true},
    uint32:  {id: 0x86, size: 4, invalid: 0xFFFFFFFF},
    string:  {id: 0x07, size: 1, invalid: 0},
    float32: {id: 0x88, size: 4, invalid: null, float: true},
    float64: {id: 0x89, size: 8, invalid: null, float: true},
    uint8z:  {id: 0x0A, size: 1, invalid: 0, z: true},
    uint16z: {id: 0x8B, size: 2, invalid: 0, z: true},
    uint32z: {id: 0x8C, size: 4, invalid: 0, z: true},
    byte:    {id: 0x0D, size: 1, invalid: 0xFF},
    sint64:  {id: 0x8E, size: 8, invalid: 0x7FFFFFFFFFFFFFFFn, signed: true, big: true},
    uint64:  {id: 0x8F, size: 8, invalid: 0xFFFFFFFFFFFFFFFFn, big: true},
    uint64z: {id: 0x90, size: 8, invalid: 0n, z: true, big: true},
};
/** @type {Map<number, string>} base type id (low 5 bits) -> name */
const BASE_BY_ID = new Map(Object.entries(BASE).map(([name, t]) => [t.id & 0x1F, name]));

const list = (...names) => Object.fromEntries(names.map((n, i) => [i, n]).filter(([, n]) => n));

// enum types: value -> name; base type
/** @type {Record<string, {base: string, values: Record<number, string>}>} */
const TYPES = {
    file: {base: 'enum', values: {1: 'device', 2: 'settings', 3: 'sport', 4: 'activity', 5: 'workout', 6: 'course', 7: 'schedules',
                                  9: 'weight', 10: 'totals', 11: 'goals', 14: 'blood_pressure', 15: 'monitoring_a', 20: 'activity_summary',
                                  28: 'monitoring_daily', 32: 'monitoring_b', 34: 'segment', 35: 'segment_list', 40: 'exd_configuration'}},
    manufacturer: {base: 'uint16', values: {1: 'garmin', 2: 'garmin_fr405_antfs', 13: 'dynastream_oem', 15: 'dynastream', 23: 'suunto',
                                            32: 'wahoo_fitness', 89: 'tacx', 95: 'stryd', 255: 'development', 260: 'zwift',
                                            265: 'strava', 289: 'hammerhead', 294: 'coros'}},
    sport: {base: 'enum', values: {...list('generic', 'running', 'cycling', 'transition', 'fitness_equipment', 'swimming', 'basketball',
        'soccer', 'tennis', 'american_football', 'training', 'walking', 'cross_country_skiing', 'alpine_skiing', 'snowboarding', 'rowing',
        'mountaineering', 'hiking', 'multisport', 'paddling', 'flying', 'e_biking', 'motorcycling', 'boating', 'driving', 'golf',
        'hang_gliding', 'horseback_riding', 'hunting', 'fishing', 'inline_skating', 'rock_climbing', 'sailing', 'ice_skating', 'sky_diving',
        'snowshoeing', 'snowmobiling', 'stand_up_paddleboarding', 'surfing', 'wakeboarding', 'water_skiing', 'kayaking', 'rafting',
        'windsurfing', 'kitesurfing', 'tactical', 'jumpmaster', 'boxing', 'floor_climbing', 'baseball'),
        53: 'diving', 62: 'hiit', 64: 'racket', 65: 'wheelchair_push_walk', 66: 'wheelchair_push_run', 67: 'meditation', 69: 'disc_golf',
        71: 'cricket', 72: 'rugby', 73: 'hockey', 74: 'lacrosse', 75: 'volleyball', 76: 'water_tubing', 77: 'wakesurfing',
        80: 'mixed_martial_arts', 82: 'snorkeling', 83: 'dance', 84: 'jump_rope', 254: 'all'}},
    sub_sport: {base: 'enum', values: {...list('generic', 'treadmill', 'street', 'trail', 'track', 'spin', 'indoor_cycling', 'road',
        'mountain', 'downhill', 'recumbent', 'cyclocross', 'hand_cycling', 'track_cycling', 'indoor_rowing', 'elliptical', 'stair_climbing',
        'lap_swimming', 'open_water', 'flexibility_training', 'strength_training', 'warm_up', 'match', 'exercise', 'challenge',
        'indoor_skiing', 'cardio_training', 'indoor_walking', 'e_bike_fitness', 'bmx', 'casual_walking', 'speed_walking',
        'bike_to_run_transition', 'run_to_bike_transition', 'swim_to_bike_transition', 'atv', 'motocross', 'backcountry', 'resort',
        'rc_drone', 'wingsuit', 'whitewater', 'skate_skiing', 'yoga', 'pilates', 'indoor_running', 'gravel_cycling', 'e_bike_mountain',
        'commuting', 'mixed_surface', 'navigate', 'track_me', 'map', 'single_gas_diving', 'multi_gas_diving', 'gauge_diving',
        'apnea_diving', 'apnea_hunting', 'virtual_activity', 'obstacle'), 254: 'all'}},
    event: {base: 'enum', values: {0: 'timer', 3: 'workout', 4: 'workout_step', 5: 'power_down', 6: 'power_up', 7: 'off_course',
        8: 'session', 9: 'lap', 10: 'course_point', 11: 'battery', 12: 'virtual_partner_pace', 13: 'hr_high_alert', 14: 'hr_low_alert',
        15: 'speed_high_alert', 16: 'speed_low_alert', 17: 'cad_high_alert', 18: 'cad_low_alert', 19: 'power_high_alert',
        20: 'power_low_alert', 21: 'recovery_hr', 22: 'battery_low', 23: 'time_duration_alert', 24: 'distance_duration_alert',
        25: 'calorie_duration_alert', 26: 'activity', 27: 'fitness_equipment', 28: 'length', 32: 'user_marker', 33: 'sport_point',
        36: 'calibration', 42: 'front_gear_change', 43: 'rear_gear_change', 44: 'rider_position_change', 45: 'elev_high_alert',
        46: 'elev_low_alert', 47: 'comm_timeout'}},
    event_type: {base: 'enum', values: list('start', 'stop', 'consecutive_depreciated', 'marker', 'stop_all', 'begin_depreciated',
        'end_depreciated', 'end_all_depreciated', 'stop_disable', 'stop_disable_all')},
    lap_trigger: {base: 'enum', values: list('manual', 'time', 'distance', 'position_start', 'position_lap', 'position_waypoint',
        'position_marked', 'session_end', 'fitness_equipment')},
    intensity: {base: 'enum', values: list('active', 'rest', 'warmup', 'cooldown', 'recovery', 'interval', 'other')},
    session_trigger: {base: 'enum', values: list('activity_end', 'manual', 'auto_multi_sport', 'fitness_equipment')},
    activity: {base: 'enum', values: list('manual', 'auto_multi_sport')},
    wkt_step_duration: {base: 'enum', values: list('time', 'distance', 'hr_less_than', 'hr_greater_than', 'calories', 'open',
        'repeat_until_steps_cmplt', 'repeat_until_time', 'repeat_until_distance', 'repeat_until_calories', 'repeat_until_hr_less_than',
        'repeat_until_hr_greater_than', 'repeat_until_power_less_than', 'repeat_until_power_greater_than', 'power_less_than',
        'power_greater_than', 'training_peaks_tss', 'repeat_until_power_last_lap_less_than', 'repeat_until_max_power_last_lap_less_than',
        'power_3s_less_than', 'power_10s_less_than', 'power_30s_less_than', 'power_3s_greater_than', 'power_10s_greater_than',
        'power_30s_greater_than', 'power_lap_less_than', 'power_lap_greater_than', 'repeat_until_training_peaks_tss',
        'repetition_time', 'reps')},
    wkt_step_target: {base: 'enum', values: list('speed', 'heart_rate', 'open', 'cadence', 'power', 'grade', 'resistance',
        'power_3s', 'power_10s', 'power_30s', 'power_lap', 'swim_stroke', 'speed_lap', 'heart_rate_lap')},
};

/** @type {Array<{num: number, name: string, fields: Array<[number, string, string, number?, number?]>}>} */
const MESSAGES = [
    {num: 0, name: 'file_id', fields: [
        [0, 'type', 'file'], [1, 'manufacturer', 'manufacturer'], [2, 'product', 'uint16'], [3, 'serial_number', 'uint32z'],
        [4, 'time_created', 'date_time'], [5, 'number', 'uint16'], [8, 'product_name', 'string'],
    ]},
    {num: 49, name: 'file_creator', fields: [[0, 'software_version', 'uint16'], [1, 'hardware_version', 'uint8']]},
    {num: 12, name: 'sport', fields: [[0, 'sport', 'sport'], [1, 'sub_sport', 'sub_sport'], [3, 'name', 'string']]},
    {num: 21, name: 'event', fields: [
        [253, 'timestamp', 'date_time'], [0, 'event', 'event'], [1, 'event_type', 'event_type'], [2, 'data16', 'uint16'],
        [3, 'data', 'uint32'], [4, 'event_group', 'uint8'],
    ]},
    {num: 20, name: 'record', fields: [
        [253, 'timestamp', 'date_time'], [0, 'position_lat', 'sint32'], [1, 'position_long', 'sint32'],
        [2, 'altitude', 'uint16', 5, 500], [3, 'heart_rate', 'uint8'], [4, 'cadence', 'uint8'], [5, 'distance', 'uint32', 100],
        [6, 'speed', 'uint16', 1000], [7, 'power', 'uint16'], [9, 'grade', 'sint16', 100], [13, 'temperature', 'sint8'],
        [29, 'accumulated_power', 'uint32'], [30, 'left_right_balance', 'uint8'], [39, 'vertical_oscillation', 'uint16', 10],
        [40, 'stance_time_percent', 'uint16', 100], [41, 'stance_time', 'uint16', 10], [53, 'fractional_cadence', 'uint8', 128],
        [54, 'total_hemoglobin_conc', 'uint16', 100], [57, 'saturated_hemoglobin_percent', 'uint16', 10],
        [73, 'enhanced_speed', 'uint32', 1000], [78, 'enhanced_altitude', 'uint32', 5, 500], [83, 'vertical_ratio', 'uint16', 100],
        [84, 'stance_time_balance', 'uint16', 100], [85, 'step_length', 'uint16', 10], [99, 'respiration_rate', 'uint8'],
        [108, 'enhanced_respiration_rate', 'uint16', 100], [139, 'core_temperature', 'uint16', 100],
    ]},
    {num: 19, name: 'lap', fields: [
        [254, 'message_index', 'uint16'], [253, 'timestamp', 'date_time'], [0, 'event', 'event'], [1, 'event_type', 'event_type'],
        [2, 'start_time', 'date_time'], [7, 'total_elapsed_time', 'uint32', 1000], [8, 'total_timer_time', 'uint32', 1000],
        [9, 'total_distance', 'uint32', 100], [11, 'total_calories', 'uint16'], [13, 'avg_speed', 'uint16', 1000],
        [14, 'max_speed', 'uint16', 1000], [15, 'avg_heart_rate', 'uint8'], [16, 'max_heart_rate', 'uint8'],
        [17, 'avg_cadence', 'uint8'], [18, 'max_cadence', 'uint8'], [19, 'avg_power', 'uint16'], [20, 'max_power', 'uint16'],
        [23, 'intensity', 'intensity'], [24, 'lap_trigger', 'lap_trigger'], [25, 'sport', 'sport'], [26, 'event_group', 'uint8'],
        [33, 'normalized_power', 'uint16'], [39, 'sub_sport', 'sub_sport'],
        [84, 'avg_total_hemoglobin_conc', 'uint16', 100], [87, 'avg_saturated_hemoglobin_percent', 'uint16', 10],
        [110, 'enhanced_avg_speed', 'uint32', 1000], [111, 'enhanced_max_speed', 'uint32', 1000],
        [158, 'avg_core_temperature', 'uint16', 100], [160, 'max_core_temperature', 'uint16', 100],
    ]},
    {num: 18, name: 'session', fields: [
        [254, 'message_index', 'uint16'], [253, 'timestamp', 'date_time'], [0, 'event', 'event'], [1, 'event_type', 'event_type'],
        [2, 'start_time', 'date_time'], [5, 'sport', 'sport'], [6, 'sub_sport', 'sub_sport'],
        [7, 'total_elapsed_time', 'uint32', 1000], [8, 'total_timer_time', 'uint32', 1000], [9, 'total_distance', 'uint32', 100],
        [11, 'total_calories', 'uint16'], [14, 'avg_speed', 'uint16', 1000], [15, 'max_speed', 'uint16', 1000],
        [16, 'avg_heart_rate', 'uint8'], [17, 'max_heart_rate', 'uint8'], [18, 'avg_cadence', 'uint8'], [19, 'max_cadence', 'uint8'],
        [20, 'avg_power', 'uint16'], [21, 'max_power', 'uint16'], [25, 'first_lap_index', 'uint16'], [26, 'num_laps', 'uint16'],
        [27, 'event_group', 'uint8'], [28, 'trigger', 'session_trigger'], [34, 'normalized_power', 'uint16'],
        [35, 'training_stress_score', 'uint16', 10], [36, 'intensity_factor', 'uint16', 1000], [45, 'threshold_power', 'uint16'],
        [95, 'avg_total_hemoglobin_conc', 'uint16', 100], [98, 'avg_saturated_hemoglobin_percent', 'uint16', 10],
        [124, 'enhanced_avg_speed', 'uint32', 1000], [125, 'enhanced_max_speed', 'uint32', 1000],
        [208, 'avg_core_temperature', 'uint16', 100], [210, 'max_core_temperature', 'uint16', 100],
    ]},
    {num: 34, name: 'activity', fields: [
        [253, 'timestamp', 'date_time'], [0, 'total_timer_time', 'uint32', 1000], [1, 'num_sessions', 'uint16'],
        [2, 'type', 'activity'], [3, 'event', 'event'], [4, 'event_type', 'event_type'], [5, 'local_timestamp', 'uint32'],
        [6, 'event_group', 'uint8'],
    ]},
    {num: 78, name: 'hrv', fields: [[0, 'time', 'uint16', 1000]]},
    {num: 26, name: 'workout', fields: [
        [4, 'sport', 'sport'], [5, 'capabilities', 'uint32z'], [6, 'num_valid_steps', 'uint16'], [8, 'wkt_name', 'string'],
        [11, 'sub_sport', 'sub_sport'], [17, 'wkt_description', 'string'],
    ]},
    {num: 27, name: 'workout_step', fields: [
        [254, 'message_index', 'uint16'], [0, 'wkt_step_name', 'string'], [1, 'duration_type', 'wkt_step_duration'],
        [2, 'duration_value', 'uint32'], [3, 'target_type', 'wkt_step_target'], [4, 'target_value', 'uint32'],
        [5, 'custom_target_value_low', 'uint32'], [6, 'custom_target_value_high', 'uint32'], [7, 'intensity', 'intensity'],
        [8, 'notes', 'string'], [19, 'secondary_target_type', 'wkt_step_target'], [20, 'secondary_target_value', 'uint32'],
        [21, 'secondary_custom_target_value_low', 'uint32'], [22, 'secondary_custom_target_value_high', 'uint32'],
    ]},
    {num: 31, name: 'course', fields: [[4, 'sport', 'sport'], [5, 'name', 'string'], [6, 'capabilities', 'uint32z'], [7, 'sub_sport', 'sub_sport']]},
    {num: 206, name: 'field_description', fields: [
        [0, 'developer_data_index', 'uint8'], [1, 'field_definition_number', 'uint8'], [2, 'fit_base_type_id', 'uint8'],
        [3, 'field_name', 'string'], [4, 'array', 'uint8'], [6, 'scale', 'uint8'], [7, 'offset', 'sint8'], [8, 'units', 'string'],
        [14, 'native_mesg_num', 'uint16'], [15, 'native_field_num', 'uint8'],
    ]},
    {num: 207, name: 'developer_data_id', fields: [
        [0, 'developer_id', 'byte'], [1, 'application_id', 'byte'], [2, 'manufacturer_id', 'manufacturer'],
        [3, 'developer_data_index', 'uint8'], [4, 'application_version', 'uint32'],
    ]},
];

/** @typedef {{num: number, name: string, type: string, base: string, scale: number, offset: number, enumType: string | null, date: boolean}} FieldDef */

/** @param {[number, string, string, number?, number?]} f @returns {FieldDef} */
function fieldDef([num, name, type, scale = 1, offset = 0]) {
    const date = type === 'date_time';
    const enumType = TYPES[type] ? type : null;
    const base = date ? 'uint32' : enumType ? TYPES[type].base : type;
    if(!BASE[base]) throw new Error(`FIT profile: unknown type ${type}`);
    return {num, name, type, base, scale, offset, enumType, date};
}

/** @type {Map<number, {num: number, name: string, byNum: Map<number, FieldDef>, byName: Map<string, FieldDef>}>} */
const MESG_BY_NUM = new Map();
/** @type {Map<string, number>} */
const MESG_BY_NAME = new Map();
for(const m of MESSAGES) {
    const defs = m.fields.map(fieldDef);
    MESG_BY_NUM.set(m.num, {num: m.num, name: m.name, byNum: new Map(defs.map(d => [d.num, d])), byName: new Map(defs.map(d => [d.name, d]))});
    MESG_BY_NAME.set(m.name, m.num);
}

// message numbers by constant name, as FILE_ID, RECORD, …
const MESG_NUM = Object.freeze(Object.fromEntries(MESSAGES.map(m => [m.name.toUpperCase(), m.num])));

/** @type {Record<string, Map<string, number>>} enum name -> value, per type */
const ENUM_VALUE = Object.fromEntries(Object.entries(TYPES).map(([t, {values}]) =>
    [t, new Map(Object.entries(values).map(([v, n]) => [n, Number(v)]))]));

export { FIT_EPOCH_S, FIT_EPOCH_MS, BASE, BASE_BY_ID, TYPES, MESSAGES, MESG_BY_NUM, MESG_BY_NAME, MESG_NUM, ENUM_VALUE };
