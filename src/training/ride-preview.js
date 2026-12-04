// @ts-check
//
// A ride's preview for the feed: a short line of power (else the height
// profile, else heart rate, else speed) and a thinned GPS track.
//
//   ridePreview(samples, {points, trackPoints})
//     -> {plot: {key, values} | null, track: [{lat, lon}]} or null when there's nothing to show
//

const KEYS = ['power', 'altitude', 'heartRate', 'speed'];

const num = v => typeof v === 'number' && Number.isFinite(v);

// bucket means of the values there are, so a short spike doesn't vanish
// between picked samples; a bucket without any (a pause) keeps the last level
function downsample(values, n) {
    const size = Math.max(1, values.length / n);
    const out = [];
    let last = 0;
    for(let i = 0; i * size < values.length; i++) {
        const a = Math.floor(i * size), b = Math.min(values.length, Math.max(a + 1, Math.floor((i + 1) * size)));
        let sum = 0, count = 0;
        for(let k = a; k < b; k++) if(num(values[k])) { sum += values[k]; count++; }
        if(count) last = Math.round(sum / count);
        out.push(last);
    }
    return out;
}

function ridePreview(samples = [], {points = 120, trackPoints = 200} = {}) {
    let plot = null;
    for(const key of KEYS) {
        const vals = samples.map(s => s?.[key]);
        // altitude can be 0 or below (sea level); a flat line says nothing
        const ok = key === 'altitude' ? vals.filter(num) : vals.filter(v => num(v) && v > 0);
        if(ok.length < 30) continue;
        if(key === 'altitude') {
            let lo = ok[0], hi = ok[0];
            for(let i = 1; i < ok.length; i++) {
                if(ok[i] < lo) lo = ok[i];
                if(ok[i] > hi) hi = ok[i];
            }
            if(hi - lo < 5) continue;
        }
        plot = {key, values: downsample(vals, points)};
        break;
    }
    const gps = samples.filter(s => num(s?.lat) && num(s?.lon) && !(s.lat === 0 && s.lon === 0));
    const step = Math.max(1, Math.ceil(gps.length / trackPoints));
    const track = gps.length >= 2
        ? gps.filter((_, i) => i % step === 0 || i === gps.length - 1).map(s => ({lat: s.lat, lon: s.lon}))
        : [];
    return plot || track.length ? {plot, track} : null;
}

export { ridePreview };
