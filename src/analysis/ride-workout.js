// @ts-check
//
// The workout a ride followed, for its analysis:
//   - the plan entry linked to the ride (or that day's with the ride's
//     workout), but only when that is the workout ridden: a ride linked to
//     the day's plan may have followed another workout from the library;
//   - else the ridden workout from the library, by id, else by name (the
//     built-in workouts get new ids each time the app loads).
//
//   rideWorkout(summary, planEntries, library) -> workout | null
//

function rideWorkout(summary, entries = [], library = []) {
    const ridden = summary?.workoutId ?? null;
    const name = summary?.name ?? null;
    const same = w => !!w && (w.id === ridden || (!!name && w.meta?.name === name));
    const entry = entries.find(e => e.rideId && e.rideId === summary?.id) ??
                  entries.find(e => ridden && e.day === summary?.day && e.workout?.id === ridden);
    const planned = entry?.workout ?? null;
    // a ride without a workout (free ride) keeps its plan's
    if(planned && (!ridden || same(planned))) return planned;
    if(!ridden) return null;
    return library.find(w => w.id === ridden) ?? library.find(same) ?? null;
}

export { rideWorkout };
