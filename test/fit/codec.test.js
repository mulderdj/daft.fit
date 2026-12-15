/**
 * @jest-environment jsdom
 */
import { fit, FIT_EPOCH_MS, FitWriter, MESG_NUM, decodeFit, readFit } from '../../src/fit/fit.js';
import { crc16, checkIntegrity } from '../../src/fit/codec.js';
import { fitToSamples, readRide } from '../../src/training/fit-records.js';
import { workouts } from '../../src/workouts/workouts.js';
import { zwo } from '../../src/workouts/zwo.js';
import { pickIntervals } from '../../src/analysis/intervals.js';

const T0 = Date.UTC(2026, 10, 27, 10, 0, 0);
const SEMICIRCLES_PER_DEG = 2147483648 / 180;

function byName(decoded, name) {
    return decoded.filter(m => m.type === 'data' && m.name === name).map(m => m.fields);
}

describe('our FIT codec', () => {
    test('exports the codecs', () => {
        expect(typeof fit.localActivity.encode).toBe('function');
        expect(typeof fit.localCourse.decode).toBe('function');
        expect(fit.FITjs.decode).toBe(decodeFit);
        expect(FIT_EPOCH_MS).toBe(631065600000);
        expect(MESG_NUM.RECORD).toBe(20);
    });

    test('full encode -> decode round-trip passes the header and file CRC checks', () => {
        const records = Array.from({length: 10}, (_, i) => ({
            timestamp: T0 + i * 1000,
            power: 210 + i * 5,
            heart_rate: 140 + i,
            cadence: 88 + (i % 4),
            speed: 8.5 + i * 0.1,
            distance: i * 8.5,
        }));
        const events = [
            {timestamp: T0, type: 'start'},
            {timestamp: T0 + 9000, type: 'stop'},
        ];
        const laps = [
            {start_time: T0, timestamp: T0 + 9000},
        ];

        const view = fit.localActivity.encode({records, laps, events, ftp: 265});
        expect(view).toBeInstanceOf(DataView);
        expect(view.byteOffset).toBe(0);
        expect(view.byteLength).toBe(view.buffer.byteLength);

        expect(fit.CRC.isValid(view)).toBe(true);
        const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
        expect(fit.CRC.getHeaderCRC(view).number).toBe(crc16(bytes, 0, 12));
        expect(fit.CRC.getFileCRC(view).number).toBe(crc16(bytes, 0, bytes.length - 2));
        // the CRC of the FIT protocol's reference check value
        expect(crc16(new TextEncoder().encode('123456789'))).toBe(0xBB3D);

        const all = readFit(view);
        const count = name => all.filter(m => m.name === name).length;
        expect(count('file_id')).toBe(1);
        expect(all[0].name).toBe('file_id');
        expect(all[0].fields.type).toBe('activity');
        expect(all[0].fields.manufacturer).toBe('garmin');
        expect(count('file_creator')).toBe(1);
        expect(count('record')).toBe(10);
        expect(count('event')).toBe(2);
        expect(count('lap')).toBe(1);
        expect(count('session')).toBe(1);
        expect(byName(all, 'session')[0].threshold_power).toBe(265);
        expect(count('activity')).toBe(1);

        // Normalized FITjs.decode accepts DataView, Uint8Array, and offset views
        const subBuf = new Uint8Array(bytes.length + 16);
        subBuf.set(bytes, 8);
        const offsetView = new DataView(subBuf.buffer, 8, bytes.length);

        for(const input of [view, bytes, view.buffer, offsetView]) {
            const decoded = fit.FITjs.decode(input);
            const recs = byName(decoded, 'record');
            expect(recs).toHaveLength(10);
            expect(recs[0].timestamp).toBe(T0);
            expect(recs[9].timestamp).toBe(T0 + 9000);
            expect(recs[0].power).toBe(210);
            expect(recs[0].heart_rate).toBe(140);
            expect(recs[0].cadence).toBe(88);
        }
    });

    test('indoor ride omits absent sensors: no (0, 0) Null Island GPS, no 0 bpm HR, no 0 rpm cadence', () => {
        const records = [
            {
                timestamp: T0,
                position_lat: 0,
                position_long: 0,
                altitude: 0,
                grade: 0,
                heart_rate: 0,
                cadence: 0,
                power: 200,
                speed: 8.5,
                distance: 0,
                total_hemoglobin_conc: 0,
                saturated_hemoglobin_percent: 0,
                core_temperature: 0,
            },
            {
                timestamp: T0 + 1000,
                position_lat: 0,
                position_long: 0,
                altitude: 0,
                grade: 0,
                heart_rate: 0,
                cadence: 0,
                power: 220,
                speed: 9.0,
                distance: 9,
                total_hemoglobin_conc: 0,
                saturated_hemoglobin_percent: 0,
                core_temperature: 0,
            },
        ];

        const view = fit.localActivity.encode({records, laps: [], ftp: 250});
        expect(checkIntegrity(view)).toBe(true);

        const decoded = fit.FITjs.decode(view);
        const rec0 = byName(decoded, 'record')[0];
        expect(rec0.position_lat).toBeUndefined();
        expect(rec0.position_long).toBeUndefined();
        expect(rec0.altitude).toBeUndefined();
        expect(rec0.grade).toBeUndefined();
        expect(rec0.heart_rate).toBeUndefined();
        expect(rec0.cadence).toBeUndefined();
        expect(rec0.total_hemoglobin_conc).toBeUndefined();
        expect(rec0.saturated_hemoglobin_percent).toBeUndefined();
        expect(rec0.core_temperature).toBeUndefined();
        expect(rec0.power).toBe(200);
        expect(rec0.speed).toBeCloseTo(8.5, 2);
        expect(rec0.distance).toBe(0);

        const session = byName(decoded, 'session')[0];
        expect(session.sport).toBe('cycling');
        expect(session.sub_sport).toBe('virtual_activity');
        expect(session.avg_heart_rate).toBeUndefined();
        expect(session.max_heart_rate).toBeUndefined();
        expect(session.avg_cadence).toBeUndefined();
        expect(session.max_cadence).toBeUndefined();
        expect(session.avg_power).toBe(210);
        expect(session.max_power).toBe(220);
        expect(session.total_distance).toBe(9);
        expect(session.threshold_power).toBe(250);
    });

    test('converts GPS degrees to semicircles, preserves existing semicircles, and retains elevation, HR, cadence, Moxy, and core temp', () => {
        const degLat = 52.3676;
        const degLon = 4.9041;
        const semiLat = 620001200;
        const semiLon = 58000900;

        const records = [
            {
                timestamp: T0,
                position_lat: degLat,
                position_long: degLon,
                altitude: 0,       // genuine sea level on a GPS ride
                grade: 0,          // genuine flat grade on a GPS ride
                heart_rate: 142,
                cadence: 0,        // genuine coasting (cadence > 0 in next record)
                power: 0,          // genuine coasting power
                speed: 10.0,
                distance: 10,
                total_hemoglobin_conc: 12.4,
                saturated_hemoglobin_percent: 64.5,
                core_temperature: 37.8,
            },
            {
                timestamp: T0 + 1000,
                position_lat: semiLat,
                position_long: semiLon,
                altitude: 12.4,
                grade: 2.5,
                heart_rate: 156,
                cadence: 92,
                power: 260,
                speed: 9.2,
                distance: 19.2,
                total_hemoglobin_conc: 12.5,
                saturated_hemoglobin_percent: 61.0,
                core_temperature: 38.1,
            },
            {
                // Single GPS dropout (0, 0) and zeroed Moxy/core-temp mid-ride
                timestamp: T0 + 2000,
                position_lat: 0,
                position_long: 0,
                altitude: 13.0,
                grade: 1.0,
                heart_rate: 158,
                cadence: 90,
                power: 250,
                speed: 9.0,
                distance: 28.2,
                total_hemoglobin_conc: 0,
                saturated_hemoglobin_percent: 0,
                core_temperature: 0,
            },
        ];

        const view = fit.localActivity.encode({records, laps: []});
        const decoded = fit.FITjs.decode(view);
        const recs = byName(decoded, 'record');

        expect(recs[0].position_lat).toBe(Math.round(degLat * SEMICIRCLES_PER_DEG));
        expect(recs[0].position_long).toBe(Math.round(degLon * SEMICIRCLES_PER_DEG));
        expect(recs[0].altitude).toBeCloseTo(0, 1);
        expect(recs[0].grade).toBeCloseTo(0, 1);
        expect(recs[0].heart_rate).toBe(142);
        expect(recs[0].cadence).toBe(0);
        expect(recs[0].power).toBe(0);
        expect(recs[0].total_hemoglobin_conc).toBeCloseTo(12.4, 1);
        expect(recs[0].saturated_hemoglobin_percent).toBeCloseTo(64.5, 1);
        expect(recs[0].core_temperature).toBeCloseTo(37.8, 2);

        expect(recs[1].position_lat).toBe(semiLat);
        expect(recs[1].position_long).toBe(semiLon);
        expect(recs[1].altitude).toBeCloseTo(12.4, 1);
        expect(recs[1].grade).toBeCloseTo(2.5, 1);
        expect(recs[1].heart_rate).toBe(156);
        expect(recs[1].cadence).toBe(92);
        expect(recs[1].power).toBe(260);

        expect(recs[2].position_lat).toBeUndefined();
        expect(recs[2].position_long).toBeUndefined();
        expect(recs[2].altitude).toBeCloseTo(13.0, 1);
        expect(recs[2].grade).toBeCloseTo(1.0, 1);
        expect(recs[2].heart_rate).toBe(158);
        expect(recs[2].cadence).toBe(90);
        expect(recs[2].total_hemoglobin_conc).toBeUndefined();
        expect(recs[2].saturated_hemoglobin_percent).toBeUndefined();
        expect(recs[2].core_temperature).toBeUndefined();

        const session = byName(decoded, 'session')[0];
        expect(session.sub_sport).toBe('generic');
        expect(session.avg_heart_rate).toBe(152);
        expect(session.max_heart_rate).toBe(158);
        expect(session.avg_cadence).toBe(60);
        expect(session.max_cadence).toBe(92);
        expect(session.avg_power).toBe(170);
        expect(session.max_power).toBe(260);
    });

    test('multi-lap summary stats compute per-lap averages, maxima, distance delta, triggers, and sub_sport', () => {
        const records = [
            {timestamp: T0,        power: 150, heart_rate: 130, cadence: 80, speed: 8.0,  distance: 0},
            {timestamp: T0 + 1000, power: 170, heart_rate: 134, cadence: 84, speed: 8.5,  distance: 8.5},
            {timestamp: T0 + 2000, power: 300, heart_rate: 162, cadence: 92, speed: 10.5, distance: 19.0},
            {timestamp: T0 + 3000, power: 320, heart_rate: 168, cadence: 96, speed: 11.0, distance: 30.0},
        ];
        const laps = [
            {start_time: T0,        timestamp: T0 + 1000},
            {start_time: T0 + 2000, timestamp: T0 + 3000},
        ];

        const view = fit.localActivity.encode({records, laps, ftp: 250});
        expect(fit.CRC.isValid(view)).toBe(true);

        const decoded = fit.FITjs.decode(view);
        const lapMsgs = byName(decoded, 'lap');

        expect(lapMsgs).toHaveLength(2);
        expect(lapMsgs[0]).toMatchObject({
            avg_power: 160,
            max_power: 170,
            avg_heart_rate: 132,
            max_heart_rate: 134,
            avg_cadence: 82,
            max_cadence: 84,
            sport: 'cycling',
            sub_sport: 'virtual_activity',
            lap_trigger: 'manual',
            intensity: 'active',
        });
        expect(lapMsgs[0].total_distance).toBeCloseTo(8.5, 1);

        expect(lapMsgs[1]).toMatchObject({
            avg_power: 310,
            max_power: 320,
            avg_heart_rate: 165,
            max_heart_rate: 168,
            avg_cadence: 94,
            max_cadence: 96,
            sport: 'cycling',
            sub_sport: 'virtual_activity',
            lap_trigger: 'session_end',
        });
        expect(lapMsgs[1].total_distance).toBeCloseTo(11.0, 1);

        const session = byName(decoded, 'session')[0];
        expect(session.num_laps).toBe(2);
    });

    test('HRV beat-to-beat RR intervals (padded with 0xFFFF sentinels) encode and decode accurately', () => {
        const pad = xs => [...xs, ...Array(5 - xs.length).fill(0xFFFF)];
        const records = [
            {timestamp: T0, power: 195, heart_rate: 68, cadence: 85, speed: 8.0, distance: 0},
            {time: pad([0.882, 0.906])},
            {timestamp: T0 + 1000, power: 205, heart_rate: 70, cadence: 86, speed: 8.2, distance: 8.2},
            {time: pad([0.854])},
        ];

        const view = fit.localActivity.encode({records, laps: [], events: []});
        expect(fit.CRC.isValid(view)).toBe(true);

        const decoded = fit.FITjs.decode(view);
        const hrv = byName(decoded, 'hrv');
        expect(hrv).toHaveLength(2);
        expect(hrv[0].time[0]).toBeCloseTo(0.882, 3);
        expect(hrv[0].time[1]).toBeCloseTo(0.906, 3);
        expect(hrv[0].time.slice(2)).toEqual([null, null, null]);
        expect(hrv[1].time[0]).toBeCloseTo(0.854, 3);
        expect(hrv[1].time.slice(1)).toEqual([null, null, null, null]);
    });

    test('structured workout steps encode into workout + workout_step messages when provided', () => {
        const workout = {
            meta: {name: 'VO2 2x3', description: 'Crisp aerobic intervals'},
            intervals: [
                {duration: 300, steps: [{duration: 300, power: 0.55, name: 'Warmup'}]},
                {duration: 180, steps: [{duration: 180, power: 1.15, cadence: 95, name: 'Work'}]},
                {duration: 300, steps: [{duration: 300, power: 0.50, name: 'Cooldown'}]},
            ],
        };
        const records = [
            {timestamp: T0, power: 138, heart_rate: 120, cadence: 85, speed: 7.5, distance: 0},
            {timestamp: T0 + 1000, power: 140, heart_rate: 122, cadence: 86, speed: 7.6, distance: 7.6},
        ];

        const view = fit.localActivity.encode({records, laps: [], events: [], ftp: 250, workout});
        expect(fit.CRC.isValid(view)).toBe(true);

        const decoded = fit.FITjs.decode(view);
        const wkt = byName(decoded, 'workout');
        const steps = byName(decoded, 'workout_step');

        expect(wkt).toHaveLength(1);
        expect(wkt[0].wkt_name).toBe('VO2 2x3');
        expect(wkt[0].num_valid_steps).toBe(3);

        expect(steps).toHaveLength(3);
        expect(steps[0].intensity).toBe('warmup');
        expect(steps[0].duration_type).toBe('time');
        expect(steps[0].duration_value).toBe(300000);
        expect(steps[1].wkt_step_name).toBe('Work');
        expect(steps[1].target_type).toBe('power');
        expect(steps[1].custom_target_value_low).toBe(1000 + Math.round(1.15 * 250));
        expect(steps[1].secondary_target_type).toBe('cadence');
        expect(steps[2].intensity).toBe('cooldown');
    });

    test('the ridden workout reads back from the file: a step per interval, ramps up and down, same targets', () => {
        const workout = zwo.readToInterval(workouts.find(x => x.includes('<name>Croissant Régulier</name>')));
        const ftp = 200;
        const records = Array.from({length: 120}, (_, i) => ({timestamp: T0 + i * 1000, power: 150, heart_rate: 120, cadence: 88}));
        const ride = readRide(fit.localActivity.encode({records, laps: [], events: [], ftp, workout}));
        expect(ride.workout.meta.name).toBe('Croissant Régulier');
        expect(ride.workout.intervals.map(iv => iv.duration)).toEqual(workout.intervals.map(iv => iv.duration));
        const first = ride.workout.intervals[0].steps, last = ride.workout.intervals.at(-1).steps;
        expect(first[0].power).toBe(Math.round(0.45 * ftp));               // warm-up ramps up
        expect(first.at(-1).power).toBe(Math.round(0.65 * ftp));
        expect(last[0].power).toBe(Math.round(0.65 * ftp));                // cool-down ramps down
        expect(last.at(-1).power).toBe(Math.round(0.42 * ftp));
        // the analysis target from the file matches the one from the workout itself
        const samples = Array.from({length: 4200}, (_, t) => ({t, power: 150}));
        const a = pickIntervals({workout, samples, ftp}).target, b = pickIntervals({workout: ride.workout, samples, ftp}).target;
        const off = a.filter((w, t) => Math.abs((w ?? 0) - (b[t] ?? 0)) > 2).length;
        expect(off).toBe(0);
    });

    test('a ride without a workout reads back without one', () => {
        const records = [{timestamp: T0, power: 100}, {timestamp: T0 + 1000, power: 110}];
        expect(readRide(fit.localActivity.encode({records, laps: [], events: [], ftp: 200})).workout).toBeNull();
    });

    test('decodes Connect IQ developer fields and running dynamics cleanly via fit-records', () => {
        const view = devFieldFile();

        const decoded = decodeFit(view);
        const recMsg = decoded.find(m => m.name === 'record');
        expect(recMsg.developer_fields).toEqual({form_power: 68});
        expect(recMsg.fields.form_power).toBe(68);

        const ride = readRide(view);
        expect(ride.sport).toBe('running');
        expect(ride.samples[0]).toMatchObject({
            power: 285,
            heartRate: 164,
            cadence: 89.5,
            stanceTime: 218.5,
            verticalOscillation: 82.4,
            stepLength: 1360,
        });

        const summarySamples = fitToSamples(view);
        expect(summarySamples.samples[0].cadence).toBe(89.5);
    });

    test('unsafe developer field names (__proto__, constructor) are skipped without polluting Object.prototype', () => {
        const ts = Math.round((T0 - FIT_EPOCH_MS) / 1000);
        const str = s => [...new TextEncoder().encode(s), 0];
        const protoName = str('__proto__');
        const ctorName = str('constructor');
        const units = str('u');
        const body = [
            0x40, 0, 0, 0, 0, 2, 0, 1, 0x00, 4, 4, 0x86,
            0x00, 4, ...le32(ts),
            0x41, 0, 0, 207, 0, 2, 1, 16, 0x0D, 3, 1, 0x02,
            0x01, ...Array.from({length: 16}, (_, i) => i + 1), 0,
            0x42, 0, 0, 206, 0, 5, 0, 1, 0x02, 1, 1, 0x02, 2, 1, 0x02, 3, protoName.length, 0x07, 8, units.length, 0x07,
            0x02, 0, 0, 0x84, ...protoName, ...units,
            0x42, 0, 0, 206, 0, 5, 0, 1, 0x02, 1, 1, 0x02, 2, 1, 0x02, 3, ctorName.length, 0x07, 8, units.length, 0x07,
            0x02, 0, 1, 0x84, ...ctorName, ...units,
            0x63, 0, 0, 20, 0, 2, 253, 4, 0x86, 7, 2, 0x84,
            2, 0, 2, 0, 1, 2, 0,
            0x03, ...le32(ts), ...le16(200), ...le16(42), ...le16(99),
        ];
        const decoded = decodeFit(new DataView(fileOf(body).buffer));
        const recMsg = decoded.find(m => m.name === 'record');
        expect(({}).polluted).toBeUndefined();
        expect(Object.getPrototypeOf(recMsg.developer_fields)).toBeNull();
        expect(Object.prototype.hasOwnProperty.call(recMsg.developer_fields, '__proto__')).toBe(false);
        expect(Object.prototype.hasOwnProperty.call(recMsg.developer_fields, 'constructor')).toBe(false);
    });

    test('encodes degree-only Greenwich lat/lon unconditionally as semicircles while preserving large semicircles', () => {
        const semiLat = Math.round(51.4779 * SEMICIRCLES_PER_DEG);
        const view = fit.localActivity.encode({
            records: [
                {timestamp: T0, lat: 51.4779, lon: 0.0005, speed: 8, distance: 0},
                {timestamp: T0 + 1000, position_lat: semiLat, position_long: 100, speed: 8, distance: 8},
            ],
            laps: [],
        });
        const recs = byName(fit.FITjs.decode(view), 'record');
        expect(recs[0].position_lat).toBe(semiLat);
        expect(recs[0].position_long).toBe(Math.round(0.0005 * SEMICIRCLES_PER_DEG));
        expect(recs[1].position_lat).toBe(semiLat);
        expect(recs[1].position_long).toBe(100);
    });

    test('gracefully returns empty array on malformed or non-FIT inputs', () => {
        expect(decodeFit(null)).toEqual([]);
        expect(decodeFit(new ArrayBuffer(0))).toEqual([]);
        expect(decodeFit(new DataView(new ArrayBuffer(24)))).toEqual([]);
        expect(fit.CRC.isValid(new Uint8Array(12))).toBe(false);
    });

    test('big-endian definitions, compressed timestamps and unknown fields', () => {
        const ts = Math.round((T0 - FIT_EPOCH_MS) / 1000);
        const body = [
            // definition, local 0, big-endian, record (20): timestamp uint32, power uint16, field 200 uint8
            0x40, 0, 1, 0, 20, 3, 253, 4, 0x86, 7, 2, 0x84, 200, 1, 0x02,
            0x00, ...be32(ts), 0x00, 0xC8, 7,
            // compressed timestamp header, local 0 ("0x80 | local << 5 | offset"), 3 s later
            0x80 | ((ts + 3) & 0x1F), 0, 0, 0, 0, 0x00, 0xD2, 8,
        ];
        const decoded = readFit(fileOf(body));
        const recs = byName(decoded, 'record');
        expect(recs).toHaveLength(2);
        expect(recs[0]).toMatchObject({timestamp: T0, power: 200, field_200: 7});
        expect(recs[1]).toMatchObject({timestamp: T0 + 3000, power: 210, field_200: 8});
    });

    test('an unfinished file (data size 0) and a truncated one still give what was written', () => {
        const ts = Math.round((T0 - FIT_EPOCH_MS) / 1000);
        const body = [0x40, 0, 0, 20, 0, 2, 253, 4, 0x86, 7, 2, 0x84];
        for(let i = 0; i < 3; i++) body.push(0x00, ...le32(ts + i), ...le16(200 + i));
        const unfinished = fileOf(body, {dataSize: 0, crc: false});
        expect(byName(readFit(unfinished), 'record').map(r => r.power)).toEqual([200, 201, 202]);
        const cut = fileOf(body).slice(0, 14 + body.length - 3);
        expect(byName(readFit(cut), 'record').map(r => r.power)).toEqual([200, 201]);
        expect(checkIntegrity(cut)).toBe(false);
    });

    test('the writer redefines a local type when a message changes shape', () => {
        const w = new FitWriter();
        w.onMesg(MESG_NUM.RECORD, {timestamp: T0, power: 100});
        w.onMesg(MESG_NUM.RECORD, {timestamp: T0 + 1000, power: 110, heartRate: 120});
        w.onMesg(MESG_NUM.RECORD, {timestamp: T0 + 2000, power: 120});
        w.onMesg(MESG_NUM.EVENT, {timestamp: T0, event: 'timer', eventType: 'stopAll'});
        const recs = readFit(w.close());
        expect(byName(recs, 'record').map(r => [r.power, r.heart_rate])).toEqual([[100, undefined], [110, 120], [120, undefined]]);
        expect(byName(recs, 'event')[0]).toMatchObject({event: 'timer', event_type: 'stop_all'});
    });

    test('an indoor run without a power meter, HR strap or GPS: those fields are left out, not written as 0', () => {
        // what the app records then: power 0, no heart rate, a (0, 0) position and a real 0 cadence at a stop
        const records = Array.from({length: 6}, (_, i) => ({
            timestamp: T0 + i * 1000,
            power: 0,
            cadence: i === 3 ? 0 : 80,
            speed: 3,
            distance: i * 3,
            position_lat: 0,
            position_long: 0,
            heart_rate: i < 2 ? 140 : undefined,
        }));
        const view = fit.localActivity.encode({records, sport: 'running', laps: [{start_time: T0, timestamp: T0 + 5000, avgPower: 0, maxPower: 0}]});
        const bytes = new Uint8Array(view.buffer, view.byteOffset, view.byteLength);
        expect(checkIntegrity(bytes)).toBe(true);

        // no record definition carries a position or power: nothing for Strava to draw at Null Island
        const recordFields = definedFields(bytes, MESG_NUM.RECORD);
        for(const nums of recordFields) {
            expect(nums).not.toContain(0); // position_lat
            expect(nums).not.toContain(1); // position_long
            expect(nums).not.toContain(7); // power
        }
        // heart rate only where the strap gave one
        expect(recordFields.some(nums => nums.includes(3))).toBe(true);
        expect(recordFields.some(nums => !nums.includes(3))).toBe(true);

        const recs = byName(readFit(bytes), 'record');
        expect(recs.map(r => r.heart_rate)).toEqual([140, 140, undefined, undefined, undefined, undefined]);
        expect(recs.map(r => r.cadence)).toEqual([80, 80, 80, 0, 80, 80]);
        expect(recs.every(r => r.power === undefined && r.position_lat === undefined)).toBe(true);
        const lap = byName(readFit(bytes), 'lap')[0];
        expect(lap.avg_power).toBeUndefined();
        expect(lap.max_power).toBeUndefined();

        // the app reads it back with no position and no power
        const ride = readRide(bytes);
        expect(ride.samples.length).toBeGreaterThan(0);
        expect(ride.samples.every(s => s.lat === null && s.lon === null && s.power === null)).toBe(true);
        expect(ride.samples.map(s => s.cadence)).toContain(0);
    });

    test('a ride with a power meter keeps a coasting 0 W and 0 rpm', () => {
        const records = [250, 0, 0, 240].map((power, i) => ({timestamp: T0 + i * 1000, power, cadence: power ? 90 : 0, heart_rate: 150}));
        const recs = byName(readFit(fit.localActivity.encode({records})), 'record');
        expect(recs.map(r => [r.power, r.cadence])).toEqual([[250, 90], [0, 0], [0, 0], [240, 90]]);
    });

    test('the writer leaves out a value its type cannot hold, instead of wrapping it or writing the invalid value', () => {
        const w = new FitWriter();
        // 255 is uint8's invalid value, 300 would wrap to 44, 0xFFFF is uint16's invalid value
        w.onMesg(MESG_NUM.RECORD, {timestamp: T0, heartRate: 255, cadence: 300, power: 0xFFFF, temperature: 127, positionLat: 2 ** 31});
        w.onMesg(MESG_NUM.RECORD, {timestamp: T0 + 1000, heartRate: 0, cadence: 0, power: 0, temperature: -5});
        const recs = byName(readFit(w.close()), 'record');
        expect(recs[0]).toEqual({timestamp: T0});
        expect(recs[1]).toEqual({timestamp: T0 + 1000, heart_rate: 0, cadence: 0, power: 0, temperature: -5});
    });

    test("the reader takes each base type's invalid value as absent, and a 0 as 0", () => {
        const ts = Math.round((T0 - FIT_EPOCH_MS) / 1000);
        const body = [
            // record: timestamp, position_lat/long sint32, heart_rate uint8, cadence uint8, power uint16, distance uint32
            0x40, 0, 0, 20, 0, 7, 253, 4, 0x86, 0, 4, 0x85, 1, 4, 0x85, 3, 1, 0x02, 4, 1, 0x02, 7, 2, 0x84, 5, 4, 0x86,
            0x00, ...le32(ts), ...le32(0x7FFFFFFF), ...le32(0x7FFFFFFF), 0xFF, 0xFF, ...le16(0xFFFF), ...le32(0xFFFFFFFF),
            0x00, ...le32(ts + 1), ...le32(0x7FFFFFFF), ...le32(0x7FFFFFFF), 0xFF, 0, ...le16(0), ...le32(0),
        ];
        const recs = byName(readFit(fileOf(body)), 'record');
        expect(recs[0]).toEqual({timestamp: T0});
        expect(recs[1]).toEqual({timestamp: T0 + 1000, cadence: 0, power: 0, distance: 0});
        const ride = readRide(fileOf(body));
        expect(ride.samples[0]).toMatchObject({lat: null, lon: null, heartRate: null, power: null, cadence: null});
        expect(ride.samples[1]).toMatchObject({lat: null, lon: null, heartRate: null, power: 0, cadence: 0});
    });
});

// the field numbers of each definition of a message in a file our writer made (normal headers only)
function definedFields(bytes, mesgNum) {
    const out = [];
    const sizes = [];
    let at = bytes[0];
    const end = at + (bytes[4] | bytes[5] << 8 | bytes[6] << 16 | bytes[7] << 24);
    while(at < end) {
        const header = bytes[at++];
        const local = header & 0x0F;
        if(header & 0x40) {
            const num = bytes[at + 2] | bytes[at + 3] << 8;
            const count = bytes[at + 4];
            const fields = Array.from({length: count}, (_, i) => bytes.subarray(at + 5 + i * 3, at + 8 + i * 3));
            sizes[local] = fields.reduce((s, f) => s + f[1], 0);
            if(num === mesgNum) out.push(fields.map(f => f[0]));
            at += 5 + count * 3;
        } else {
            at += sizes[local];
        }
    }
    return out;
}

const le16 = v => [v & 0xFF, (v >> 8) & 0xFF];
const le32 = v => [v & 0xFF, (v >> 8) & 0xFF, (v >> 16) & 0xFF, (v >>> 24) & 0xFF];
const be32 = v => le32(v).reverse();

// a FIT file around a body of records: 14-byte header, the body, the file CRC
function fileOf(body, {dataSize = body.length, crc = true} = {}) {
    const out = new Uint8Array(14 + body.length + 2);
    out.set([14, 0x20, ...le16(2100), ...le32(dataSize), 0x2E, 0x46, 0x49, 0x54], 0);
    out.set(le16(crc16(out, 0, 12)), 12);
    out.set(body, 14);
    if(crc) out.set(le16(crc16(out, 0, 14 + body.length)), 14 + body.length);
    return out;
}

// a running record with a Connect IQ developer field "Form Power" (uint16, watts)
function devFieldFile() {
    const ts = Math.round((T0 - FIT_EPOCH_MS) / 1000);
    const str = s => [...new TextEncoder().encode(s), 0];
    const name = str('Form Power'), units = str('watts');
    const body = [
        // file_id: type, manufacturer, time_created
        0x40, 0, 0, 0, 0, 3, 0, 1, 0x00, 1, 2, 0x84, 4, 4, 0x86,
        0x00, 4, ...le16(1), ...le32(ts),
        // developer_data_id (207): application_id (16 bytes), developer_data_index
        0x41, 0, 0, 207, 0, 2, 1, 16, 0x0D, 3, 1, 0x02,
        0x01, ...Array.from({length: 16}, (_, i) => i + 1), 0,
        // field_description (206): index, number, base type, name, units
        0x42, 0, 0, 206, 0, 5, 0, 1, 0x02, 1, 1, 0x02, 2, 1, 0x02, 3, name.length, 0x07, 8, units.length, 0x07,
        0x02, 0, 0, 0x84, ...name, ...units,
        // record with the developer field (header bit 0x20)
        0x63, 0, 0, 20, 0, 9,
        253, 4, 0x86, 7, 2, 0x84, 3, 1, 0x02, 4, 1, 0x02, 53, 1, 0x02, 6, 2, 0x84, 41, 2, 0x84, 39, 2, 0x84, 85, 2, 0x84,
        1, 0, 2, 0,
        0x03, ...le32(ts), ...le16(285), 164, 89, 64, ...le16(4100), ...le16(2185), ...le16(824), ...le16(13600), ...le16(68),
        // session: timestamp, start, elapsed, timer, sport running, sub_sport street
        0x44, 0, 0, 18, 0, 6, 253, 4, 0x86, 2, 4, 0x86, 7, 4, 0x86, 8, 4, 0x86, 5, 1, 0x00, 6, 1, 0x00,
        0x04, ...le32(ts), ...le32(ts), ...le32(1000), ...le32(1000), 1, 2,
    ];
    return new DataView(fileOf(body).buffer);
}
