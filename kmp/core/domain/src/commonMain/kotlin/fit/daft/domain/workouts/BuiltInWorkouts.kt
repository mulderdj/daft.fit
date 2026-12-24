package fit.daft.domain.workouts

import fit.daft.domain.model.Workout

/**
 * Built-in library workouts ported verbatim from `src/workouts/workouts.js`.
 */
object BuiltInWorkouts {
    val RAW_ZWO: List<String> = listOf(
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Crème Brûlée Tranquille</name>
    <category>Recovery</category>
    <description>Supple Zone 1 active recovery spin at 45-55% FTP to promote blood flow and clear residual fatigue between key training days.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="300" PowerLow="0.40" PowerHigh="0.50" Cadence="85"/>
        <SteadyState Duration="900" Power="0.50" Cadence="90">
            <textevent timeoffset="0" message="Light pressure on the pedals — keep your shoulders relaxed." duration="12"/>
        </SteadyState>
        <SteadyState Duration="600" Power="0.55" Cadence="92">
            <textevent timeoffset="0" message="Lift cadence slightly while keeping breathing effortless." duration="10"/>
        </SteadyState>
        <SteadyState Duration="600" Power="0.50" Cadence="88"/>
        <Cooldown Duration="300" PowerLow="0.50" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Guimauve Douce</name>
    <category>Recovery</category>
    <description>Soft-as-marshmallow 40-minute spin at 45-55% FTP with light cadence play. Keeps blood flowing on the day after a hard session without adding fatigue.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="300" PowerLow="0.40" PowerHigh="0.50" Cadence="85"/>
        <SteadyState Duration="900" Power="0.5" Cadence="90">
            <textevent timeoffset="0" message="Easy pressure, loose shoulders, nose breathing." duration="10"/>
        </SteadyState>
        <IntervalsT Repeat="4" OnDuration="60" OffDuration="240" OnPower="0.55" OffPower="0.48" Cadence="100" CadenceResting="88">
            <textevent timeoffset="0" message="One minute of quick, light pedalling, then settle again." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="300" Power="0.48" Cadence="88"/>
        <Cooldown Duration="300" PowerLow="0.48" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Croissant Régulier</name>
    <category>Endurance</category>
    <description>Foundational Zone 2 aerobic endurance session stepping smoothly between 65% and 73% FTP to build mitochondrial density and fat oxidation.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.65" Cadence="88"/>
        <SteadyState Duration="900" Power="0.65" Cadence="90">
            <textevent timeoffset="0" message="Settle into your endurance rhythm and sip fluids early." duration="12"/>
        </SteadyState>
        <SteadyState Duration="900" Power="0.70" Cadence="90"/>
        <SteadyState Duration="900" Power="0.73" Cadence="92">
            <textevent timeoffset="0" message="Upper Zone 2 — smooth torque all the way around the stroke." duration="12"/>
        </SteadyState>
        <SteadyState Duration="600" Power="0.66" Cadence="88"/>
        <Cooldown Duration="300" PowerLow="0.65" PowerHigh="0.42" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Far Breton Tenace</name>
    <category>Endurance</category>
    <description>75-minute cobble-country endurance ride blending steady Zone 2 cruising with controlled low-tempo rollers to build aerobic durability.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.68" Cadence="88"/>
        <SteadyState Duration="900" Power="0.68" Cadence="90"/>
        <SteadyState Duration="300" Power="0.80" Cadence="85">
            <textevent timeoffset="0" message="False-flat roller — stay seated and drive through the hips." duration="10"/>
        </SteadyState>
        <SteadyState Duration="900" Power="0.68" Cadence="90"/>
        <SteadyState Duration="300" Power="0.82" Cadence="85"/>
        <SteadyState Duration="900" Power="0.70" Cadence="90"/>
        <SteadyState Duration="300" Power="0.82" Cadence="86"/>
        <Cooldown Duration="300" PowerLow="0.65" PowerHigh="0.40" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Kouign-Amann Généreux</name>
    <category>Endurance</category>
    <description>Long, rich durability ride: two hours of Zone 2 at 65-72% FTP, then 3x8 min at 90-95% FTP on tired legs. Trains the ability to hold power late in a ride (durability; Maunder et al., Sports Med 2021).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="2400" Power="0.65" Cadence="90">
            <textevent timeoffset="0" message="Settle in for the long haul. Eat and drink every 20 minutes." duration="10"/>
        </SteadyState>
        <SteadyState Duration="2400" Power="0.7" Cadence="90"/>
        <SteadyState Duration="2400" Power="0.72" Cadence="88">
            <textevent timeoffset="0" message="Last endurance block: stay smooth and keep fuelling." duration="10"/>
        </SteadyState>
        <IntervalsT Repeat="3" OnDuration="480" OffDuration="240" OnPower="0.93" OffPower="0.6" Cadence="90" CadenceResting="85">
            <textevent timeoffset="0" message="Now the late-ride efforts: steady 90-95% FTP on tired legs." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="600" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Paris-Brest Grimpant</name>
    <category>Sweet Spot</category>
    <description>Three 12-minute alpine sweet spot climbs at 88-92% FTP separated by 4-minute valley recoveries to raise muscular endurance below threshold.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.75" Cadence="88"/>
        <IntervalsT Repeat="2" OnDuration="30" OffDuration="30" OnPower="1.02" OffPower="0.52" Cadence="98" CadenceResting="85"/>
        <SteadyState Duration="120" Power="0.52" Cadence="85"/>
        <SteadyState Duration="720" Power="0.88" Cadence="88">
            <textevent timeoffset="0" message="Climb 1 of 3 — steady alpine cadence at 88% FTP." duration="12"/>
        </SteadyState>
        <SteadyState Duration="240" Power="0.50" Cadence="85"/>
        <SteadyState Duration="720" Power="0.90" Cadence="88">
            <textevent timeoffset="0" message="Climb 2 of 3 — nudge up to 90% FTP, stay aero on the hoods." duration="12"/>
        </SteadyState>
        <SteadyState Duration="240" Power="0.50" Cadence="85"/>
        <SteadyState Duration="720" Power="0.92" Cadence="90">
            <textevent timeoffset="0" message="Final climb at 92% FTP — smooth breathing to the summit." duration="12"/>
        </SteadyState>
        <Cooldown Duration="360" PowerLow="0.60" PowerHigh="0.40" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Pain au Chocolat Fondant</name>
    <category>Sweet Spot</category>
    <description>Classic sweet-spot 3x15 min at 88-92% FTP with 5 min easy between. A lot of aerobic load for modest fatigue, building FTP and muscular endurance.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.75" Cadence="92"/>
        <IntervalsT Repeat="3" OnDuration="900" OffDuration="300" OnPower="0.9" OffPower="0.55" Cadence="90" CadenceResting="85">
            <textevent timeoffset="0" message="Sweet spot: firm but sustainable. Breathing deep, not ragged." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Opéra Implacable</name>
    <category>Threshold</category>
    <description>Classic time-trial benchmark: two sustained 20-minute blocks at 98% FTP with a 6-minute spin between efforts to anchor threshold power.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.75" Cadence="90"/>
        <IntervalsT Repeat="2" OnDuration="30" OffDuration="30" OnPower="1.06" OffPower="0.52" Cadence="100" CadenceResting="85"/>
        <SteadyState Duration="180" Power="0.50" Cadence="85"/>
        <SteadyState Duration="1200" Power="0.98" Cadence="92">
            <textevent timeoffset="0" message="First 20-minute chrono block — lock into race posture." duration="12"/>
            <textevent timeoffset="600" message="Halfway through block 1 — relax your grip and hold cadence." duration="10"/>
        </SteadyState>
        <SteadyState Duration="360" Power="0.50" Cadence="85">
            <textevent timeoffset="0" message="Drink up and reset before the second chrono effort." duration="12"/>
        </SteadyState>
        <SteadyState Duration="1200" Power="0.98" Cadence="92">
            <textevent timeoffset="0" message="Second 20-minute block — composed and even from the start." duration="12"/>
            <textevent timeoffset="900" message="Final 5 minutes — hold your line all the way to the finish." duration="10"/>
        </SteadyState>
        <Cooldown Duration="300" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Brioche Patiente</name>
    <category>Threshold</category>
    <description>Norwegian-style sub-threshold intervals: 5x6 min at 90-94% FTP with 1 min rest, held just below the second lactate threshold. Lots of time near threshold while recovering in a day (Casado et al., Int J Environ Res Public Health 2023).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.75" Cadence="92"/>
        <IntervalsT Repeat="5" OnDuration="360" OffDuration="60" OnPower="0.92" OffPower="0.5" Cadence="92" CadenceResting="85">
            <textevent timeoffset="0" message="Controlled: just below threshold. You should finish wanting one more." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Tarte Tatin Têtue</name>
    <category>Threshold</category>
    <description>Stubborn threshold 3x12 min at 95-100% FTP with 4 min easy between. Raises the power you can hold for an hour.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.8" Cadence="92"/>
        <IntervalsT Repeat="1" OnDuration="20" OffDuration="100" OnPower="1.1" OffPower="0.55" Cadence="100" CadenceResting="85"/>
        <IntervalsT Repeat="3" OnDuration="720" OffDuration="240" OnPower="0.97" OffPower="0.55" Cadence="90" CadenceResting="85">
            <textevent timeoffset="0" message="Threshold: even pacing from the first minute to the last." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Religieuse Rebelle</name>
    <category>Over-Unders</category>
    <description>Breakaway lactate-shuttling workout: three 12-minute sets alternating 2 minutes at 94% FTP with 1-minute surges at 106% FTP.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.78" Cadence="90"/>
        <SteadyState Duration="120" Power="0.52" Cadence="85"/>
        <IntervalsT Repeat="4" OnDuration="120" OffDuration="60" OnPower="0.94" OffPower="1.06" Cadence="90" CadenceResting="96"/>
        <SteadyState Duration="240" Power="0.50" Cadence="85"/>
        <IntervalsT Repeat="4" OnDuration="120" OffDuration="60" OnPower="0.94" OffPower="1.06" Cadence="90" CadenceResting="96"/>
        <SteadyState Duration="240" Power="0.50" Cadence="85"/>
        <IntervalsT Repeat="4" OnDuration="120" OffDuration="60" OnPower="0.94" OffPower="1.06" Cadence="90" CadenceResting="96"/>
        <Cooldown Duration="360" PowerLow="0.58" PowerHigh="0.40" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Saint-Honoré Ardent</name>
    <category>VO2max</category>
    <description>Five steep 4-minute VO2max climbs at 115% FTP paired with 4-minute Zone 1 recoveries to expand maximal aerobic ceiling.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.75" Cadence="90"/>
        <IntervalsT Repeat="2" OnDuration="30" OffDuration="45" OnPower="1.12" OffPower="0.50" Cadence="100" CadenceResting="85"/>
        <SteadyState Duration="150" Power="0.50" Cadence="85"/>
        <IntervalsT Repeat="5" OnDuration="240" OffDuration="240" OnPower="1.15" OffPower="0.48" Cadence="96" CadenceResting="85"/>
        <Cooldown Duration="300" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Profiterole Nerveuse</name>
    <category>VO2max</category>
    <description>High-cadence micro-intervals: two blocks of eight 40-second surges at 122% FTP with 20-second floats to keep oxygen uptake pinned.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.75" Cadence="90"/>
        <IntervalsT Repeat="2" OnDuration="20" OffDuration="40" OnPower="1.18" OffPower="0.52" Cadence="102" CadenceResting="85"/>
        <SteadyState Duration="180" Power="0.50" Cadence="85"/>
        <IntervalsT Repeat="8" OnDuration="40" OffDuration="20" OnPower="1.22" OffPower="0.45" Cadence="98" CadenceResting="85"/>
        <SteadyState Duration="300" Power="0.48" Cadence="85"/>
        <IntervalsT Repeat="8" OnDuration="40" OffDuration="20" OnPower="1.22" OffPower="0.45" Cadence="98" CadenceResting="85"/>
        <Cooldown Duration="360" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Mille-feuille Robuste</name>
    <category>VO2max</category>
    <description>Seiler 4x8 min at about 103-106% FTP (around 90% of max heart rate) with 2 min rest. Accumulating 32 min near VO2max gave bigger gains than 4x4 or 4x16 (Seiler et al., Scand J Med Sci Sports 2013).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.8" Cadence="92"/>
        <IntervalsT Repeat="2" OnDuration="30" OffDuration="90" OnPower="1.15" OffPower="0.55" Cadence="100" CadenceResting="85"/>
        <IntervalsT Repeat="4" OnDuration="480" OffDuration="120" OnPower="1.04" OffPower="0.5" Cadence="92" CadenceResting="85">
            <textevent timeoffset="0" message="Layer by layer: hard but controlled. Hold the same power every rep." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Macaron Vif</name>
    <category>VO2max</category>
    <description>Helgerud 4x4 min at about 110-115% FTP (90-95% of max heart rate) with 3 min active rest. Raised VO2max more than steady or threshold training of equal work (Helgerud et al., Med Sci Sports Exerc 2007).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.8" Cadence="92"/>
        <IntervalsT Repeat="4" OnDuration="240" OffDuration="180" OnPower="1.12" OffPower="0.55" Cadence="95" CadenceResting="85">
            <textevent timeoffset="0" message="Four minutes, strong and steady. Breathing hard by minute two." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Éclair Foudroyant</name>
    <category>VO2max</category>
    <description>Rønnestad 30/15: 3 sets of 13x(30 s at ~120% FTP / 15 s easy), 3 min between sets. Short intervals beat effort-matched 4x5 min in elite cyclists (Rønnestad et al., Scand J Med Sci Sports 2020).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.8" Cadence="92"/>
        <IntervalsT Repeat="13" OnDuration="30" OffDuration="15" OnPower="1.2" OffPower="0.5" Cadence="100" CadenceResting="88">
            <textevent timeoffset="0" message="30 on, 15 off. Keep the efforts even. Don't sprint the first one." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="180" Power="0.5" Cadence="85"/>
        <IntervalsT Repeat="13" OnDuration="30" OffDuration="15" OnPower="1.2" OffPower="0.5" Cadence="100" CadenceResting="88">
            <textevent timeoffset="0" message="Set two: same power, stay seated." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="180" Power="0.5" Cadence="85"/>
        <IntervalsT Repeat="13" OnDuration="30" OffDuration="15" OnPower="1.2" OffPower="0.5" Cadence="100" CadenceResting="88">
            <textevent timeoffset="0" message="Last set: hold it together." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Madeleine Pressée</name>
    <category>VO2max</category>
    <description>Billat 30-30: 2 sets of 10x(30 s at ~130% FTP / 30 s easy), 5 min between sets. Holds VO2 near maximum for longer than continuous efforts (Billat et al., Eur J Appl Physiol 2000, in runners).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.8" Cadence="92"/>
        <IntervalsT Repeat="10" OnDuration="30" OffDuration="30" OnPower="1.3" OffPower="0.5" Cadence="100" CadenceResting="88">
            <textevent timeoffset="0" message="30 seconds hard, 30 easy. Quick legs, steady power." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="300" Power="0.5" Cadence="85"/>
        <IntervalsT Repeat="10" OnDuration="30" OffDuration="30" OnPower="1.3" OffPower="0.5" Cadence="100" CadenceResting="88">
            <textevent timeoffset="0" message="Second set: match the first." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Chausson Furieux</name>
    <category>Anaerobic</category>
    <description>Race-winning anaerobic repeatability and sprint snap: two sets of 30-second attacks at 145% FTP plus closing 15-second sprints at 175% FTP.</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.75" Cadence="90"/>
        <IntervalsT Repeat="2" OnDuration="15" OffDuration="45" OnPower="1.35" OffPower="0.50" Cadence="105" CadenceResting="85"/>
        <SteadyState Duration="180" Power="0.50" Cadence="85"/>
        <IntervalsT Repeat="4" OnDuration="30" OffDuration="150" OnPower="1.45" OffPower="0.50" Cadence="105" CadenceResting="85"/>
        <SteadyState Duration="300" Power="0.52" Cadence="88"/>
        <IntervalsT Repeat="4" OnDuration="15" OffDuration="135" OnPower="1.75" OffPower="0.50" Cadence="112" CadenceResting="85"/>
        <Cooldown Duration="360" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Financier Fougueux</name>
    <category>Anaerobic</category>
    <description>Tabata-style 2 sets of 8x(20 s at ~170% FTP / 10 s easy), 5 min between sets. Short and brutal, building both anaerobic and aerobic capacity (Tabata et al., Med Sci Sports Exerc 1996).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.8" Cadence="92"/>
        <IntervalsT Repeat="2" OnDuration="10" OffDuration="110" OnPower="1.5" OffPower="0.55" Cadence="105" CadenceResting="85"/>
        <IntervalsT Repeat="8" OnDuration="20" OffDuration="10" OnPower="1.7" OffPower="0.45" Cadence="105" CadenceResting="85">
            <textevent timeoffset="0" message="20 on, 10 off. All in, then spin." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="300" Power="0.5" Cadence="85"/>
        <IntervalsT Repeat="8" OnDuration="20" OffDuration="10" OnPower="1.7" OffPower="0.45" Cadence="105" CadenceResting="85">
            <textevent timeoffset="0" message="Second set: dig in." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="600" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Chouquette Explosive</name>
    <category>Sprint</category>
    <description>Gibala-style sprint intervals: 6x30 s near all-out (~200% FTP) with 4 min easy. A few minutes of sprinting matched much longer endurance work for aerobic adaptations (Burgomaster et al., J Appl Physiol 2005).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.75" Cadence="92"/>
        <IntervalsT Repeat="6" OnDuration="30" OffDuration="240" OnPower="2.0" OffPower="0.45" Cadence="105" CadenceResting="85">
            <textevent timeoffset="0" message="Thirty seconds flat out. Then recover fully." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="600" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Praline Pétillante</name>
    <category>Sprint</category>
    <description>Hazell 10 s sprints: 6x10 s all-out (~250% FTP) with 4 min easy. Improved VO2max and sprint power as much as 30 s sprints (Hazell et al., Eur J Appl Physiol 2010).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.75" Cadence="92"/>
        <IntervalsT Repeat="6" OnDuration="10" OffDuration="240" OnPower="2.5" OffPower="0.45" Cadence="110" CadenceResting="85">
            <textevent timeoffset="0" message="Ten-second sprint: snap the pedals round from a rolling start." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="300" Power="0.6" Cadence="88"/>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent(),
        """
<workout_file>
    <author>DAFT.fit</author>
    <name>Canelé Costaud</name>
    <category>Strength</category>
    <description>Low-cadence torque: 3 sets of 5x(30 s at ~130% FTP at 60-70 rpm / 30 s easy), 5 min between sets. Low-cadence efforts lifted peak and threshold power more than high-cadence ones (Paton et al., J Strength Cond Res 2009).</description>
    <sportType>bike</sportType>
    <workout>
        <Warmup Duration="600" PowerLow="0.45" PowerHigh="0.70" Cadence="88"/>
        <SteadyState Duration="300" Power="0.75" Cadence="90"/>
        <IntervalsT Repeat="5" OnDuration="30" OffDuration="30" OnPower="1.3" OffPower="0.5" Cadence="65" CadenceResting="90">
            <textevent timeoffset="0" message="Big gear, 60-70 rpm. Stay seated, push through the whole stroke." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="300" Power="0.55" Cadence="88"/>
        <IntervalsT Repeat="5" OnDuration="30" OffDuration="30" OnPower="1.3" OffPower="0.5" Cadence="65" CadenceResting="90">
            <textevent timeoffset="0" message="Set two: torque, not speed." duration="10"/>
        </IntervalsT>
        <SteadyState Duration="300" Power="0.55" Cadence="88"/>
        <IntervalsT Repeat="5" OnDuration="30" OffDuration="30" OnPower="1.3" OffPower="0.5" Cadence="65" CadenceResting="90">
            <textevent timeoffset="0" message="Last set: steady upper body, strong legs." duration="10"/>
        </IntervalsT>
        <Cooldown Duration="480" PowerLow="0.55" PowerHigh="0.38" Cadence="85"/>
    </workout>
</workout_file>
        """.trimIndent()
    )

    fun all(): List<Workout> = RAW_ZWO.map { ZwoParser.readToInterval(it) }
}
