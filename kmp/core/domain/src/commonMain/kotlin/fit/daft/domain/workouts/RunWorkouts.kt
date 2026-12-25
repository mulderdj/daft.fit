package fit.daft.domain.workouts

import fit.daft.domain.model.Workout

/**
 * The built-in run workouts. Power is a share of threshold pace (1.0 = the pace held for about an hour),
 * and a Distance is in metres.
 */
object RunWorkouts {
    private fun zwo(name: String, category: String, description: String, body: String): String =
        "<workout_file><author>DAFT.fit</author><name>$name</name><category>$category</category>" +
            "<description>$description</description><sportType>run</sportType><workout>$body</workout></workout_file>"

    private val RAW_ZWO: List<String> = listOf(
        zwo(
            "Faisselle Tranquille", "Recovery",
            "25 minutes very easy, slower than feels natural. For the day after a hard session.",
            """
            <SteadyState Duration="300" Power="0.65"><textevent timeoffset="0" message="Start slower than you want to." duration="10"/></SteadyState>
            <SteadyState Duration="900" Power="0.70"><textevent timeoffset="0" message="Short, light steps. You should be able to talk all the time." duration="10"/></SteadyState>
            <SteadyState Duration="300" Power="0.65"/>
            """,
        ),
        zwo(
            "Tomme en Balade", "Endurance",
            "45 minutes easy: the pace most of your week should be run at.",
            """
            <Warmup Duration="300" PowerLow="0.68" PowerHigh="0.76"><textevent timeoffset="0" message="Ease into it." duration="10"/></Warmup>
            <SteadyState Duration="2100" Power="0.77"><textevent timeoffset="0" message="Easy running. Whole sentences, relaxed shoulders." duration="10"/></SteadyState>
            <Cooldown Duration="300" PowerLow="0.75" PowerHigh="0.65"/>
            """,
        ),
        zwo(
            "Cantal des Dix", "Endurance",
            "10 km easy, counted in distance.",
            """
            <SteadyState Distance="1000" Power="0.72"><textevent timeoffset="0" message="First kilometre gently." duration="10"/></SteadyState>
            <SteadyState Distance="8000" Power="0.78"><textevent timeoffset="0" message="Easy from here. Let the pace come to you." duration="10"/></SteadyState>
            <SteadyState Distance="1000" Power="0.72"><textevent timeoffset="0" message="Last kilometre: bring it down." duration="10"/></SteadyState>
            """,
        ),
        zwo(
            "Comté Longue Garde", "Long run",
            "A 16 km long run at an easy, even pace.",
            """
            <SteadyState Distance="2000" Power="0.74"><textevent timeoffset="0" message="Two kilometres to warm up." duration="10"/></SteadyState>
            <SteadyState Distance="13000" Power="0.79"><textevent timeoffset="0" message="Settle in. Drink little and often." duration="10"/></SteadyState>
            <SteadyState Distance="1000" Power="0.72"><textevent timeoffset="0" message="Nearly there: ease off." duration="10"/></SteadyState>
            """,
        ),
        zwo(
            "Beaufort Final Relevé", "Long run",
            "A 90-minute long run with the last 20 minutes at about marathon pace, on tired legs.",
            """
            <Warmup Duration="600" PowerLow="0.68" PowerHigh="0.77"/>
            <SteadyState Duration="3300" Power="0.78"><textevent timeoffset="0" message="Keep this easy: the work is at the end." duration="10"/></SteadyState>
            <SteadyState Duration="1200" Power="0.91"><textevent timeoffset="0" message="Twenty minutes at marathon pace. Stay tall, quick feet." duration="10"/></SteadyState>
            <Cooldown Duration="300" PowerLow="0.75" PowerHigh="0.65"/>
            """,
        ),
        zwo(
            "Chèvre Frais", "Strides",
            "35 minutes easy with 6 strides of 20 seconds: speed without the fatigue. On a treadmill, set the speed yourself if the belt is slow to follow.",
            """
            <Warmup Duration="300" PowerLow="0.68" PowerHigh="0.76"/>
            <SteadyState Duration="1200" Power="0.77"><textevent timeoffset="0" message="Easy running first." duration="10"/></SteadyState>
            <IntervalsT Repeat="6" OnDuration="20" OffDuration="70" OnPower="1.18" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds fast and relaxed, then jog." duration="10"/></IntervalsT>
            <Cooldown Duration="300" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Saint-Nectaire Soutenu", "Tempo",
            "Two blocks of 15 minutes at a comfortably hard pace, 3 minutes easy between them.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <SteadyState Duration="900" Power="0.93"><textevent timeoffset="0" message="Comfortably hard. You can still say a few words." duration="10"/></SteadyState>
            <SteadyState Duration="180" Power="0.70"><textevent timeoffset="0" message="Three minutes easy." duration="10"/></SteadyState>
            <SteadyState Duration="900" Power="0.93"><textevent timeoffset="0" message="Same pace again. Keep it even." duration="10"/></SteadyState>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Mimolette Marathon", "Tempo",
            "3 × 3 km at marathon pace with 1 km easy between: learn to hold the pace without thinking.",
            """
            <SteadyState Distance="2000" Power="0.76"><textevent timeoffset="0" message="Two kilometres to warm up." duration="10"/></SteadyState>
            <IntervalsT Repeat="3" OnDistance="3000" OffDistance="1000" OnPower="0.92" OffPower="0.76"><textevent timeoffset="0" message="Three kilometres at marathon pace." duration="10"/></IntervalsT>
            <Cooldown Duration="300" PowerLow="0.75" PowerHigh="0.65"/>
            """,
        ),
        zwo(
            "Morbier au Seuil", "Threshold",
            "3 × 10 minutes just under threshold pace, 2 minutes easy between them.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <IntervalsT Repeat="4" OnDuration="20" OffDuration="60" OnPower="1.1" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds quick and relaxed, then jog." duration="10"/></IntervalsT>
            <IntervalsT Repeat="3" OnDuration="600" OffDuration="120" OnPower="0.98" OffPower="0.68"><textevent timeoffset="0" message="Ten minutes controlled. The last one should look like the first." duration="10"/></IntervalsT>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Abondance Croisière", "Threshold",
            "5 × 1 km at threshold pace with only 1 minute of jogging between: much time at threshold, little strain.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <IntervalsT Repeat="4" OnDuration="20" OffDuration="60" OnPower="1.1" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds quick and relaxed, then jog." duration="10"/></IntervalsT>
            <IntervalsT Repeat="5" OnDistance="1000" OffDuration="60" OnPower="1.0" OffPower="0.68"><textevent timeoffset="0" message="One kilometre at threshold pace. Hard but in control." duration="10"/></IntervalsT>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Roquefort Norvégien", "VO2max",
            "4 × 4 minutes hard, 3 minutes easy between them. This session raised VO2max more than the same work done slower (Helgerud et al., Med Sci Sports Exerc 2007).",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <IntervalsT Repeat="4" OnDuration="20" OffDuration="60" OnPower="1.1" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds quick and relaxed, then jog." duration="10"/></IntervalsT>
            <IntervalsT Repeat="4" OnDuration="240" OffDuration="180" OnPower="1.06" OffPower="0.70"><textevent timeoffset="0" message="Four minutes hard. Build into it: the last minute counts most." duration="10"/></IntervalsT>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Munster Six Fois", "VO2max",
            "6 × 800 m at about 5 km race pace, 400 m jogging between them.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <IntervalsT Repeat="4" OnDuration="20" OffDuration="60" OnPower="1.1" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds quick and relaxed, then jog." duration="10"/></IntervalsT>
            <IntervalsT Repeat="6" OnDistance="800" OffDistance="400" OnPower="1.08" OffPower="0.70"><textevent timeoffset="0" message="Eight hundred metres. Same pace every time." duration="10"/></IntervalsT>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Époisses Tour de Piste", "VO2max",
            "10 × 400 m a little faster than 5 km race pace, 200 m jogging between them.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <IntervalsT Repeat="4" OnDuration="20" OffDuration="60" OnPower="1.1" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds quick and relaxed, then jog." duration="10"/></IntervalsT>
            <IntervalsT Repeat="10" OnDistance="400" OffDistance="200" OnPower="1.12" OffPower="0.66"><textevent timeoffset="0" message="One lap. Quick and relaxed, no sprint." duration="10"/></IntervalsT>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Bleu Trente-Trente", "VO2max",
            "Two sets of 10 × 30 s fast / 30 s easy: many minutes near VO2max in short pieces (Billat et al., Eur J Appl Physiol 2000). Better outdoors: a treadmill needs time to change speed.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <IntervalsT Repeat="4" OnDuration="20" OffDuration="60" OnPower="1.1" OffPower="0.68"><textevent timeoffset="0" message="Twenty seconds quick and relaxed, then jog." duration="10"/></IntervalsT>
            <IntervalsT Repeat="10" OnDuration="30" OffDuration="30" OnPower="1.15" OffPower="0.62"><textevent timeoffset="0" message="Thirty seconds fast, thirty easy. Ten times." duration="10"/></IntervalsT>
            <SteadyState Duration="240" Power="0.68"><textevent timeoffset="0" message="Four minutes easy, then once more." duration="10"/></SteadyState>
            <IntervalsT Repeat="10" OnDuration="30" OffDuration="30" OnPower="1.15" OffPower="0.62"><textevent timeoffset="0" message="Second set. Keep your form." duration="10"/></IntervalsT>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Reblochon des Cimes", "Hills",
            "8 × 60 seconds uphill at 6 % with a flat 2-minute jog between them: strength with less impact than fast running.",
            """
            <Warmup Duration="600" PowerLow="0.65" PowerHigh="0.80"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Uphill: short steps, drive the arms." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 2 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 3 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 4 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 5 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 6 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 7 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <SteadyState Duration="60" Power="0.82" Slope="6"><textevent timeoffset="0" message="Hill 8 of 8." duration="10"/></SteadyState>
            <SteadyState Duration="120" Power="0.66" Slope="0"/>
            <Cooldown Duration="600" PowerLow="0.75" PowerHigh="0.62"/>
            """,
        ),
        zwo(
            "Ossau Crescendo", "Progression",
            "45 minutes that start easy and end near threshold: 15 minutes each at easy, steady and tempo pace.",
            """
            <SteadyState Duration="900" Power="0.76"><textevent timeoffset="0" message="Fifteen minutes easy. Hold back." duration="10"/></SteadyState>
            <SteadyState Duration="900" Power="0.86"><textevent timeoffset="0" message="Steady now." duration="10"/></SteadyState>
            <SteadyState Duration="900" Power="0.95"><textevent timeoffset="0" message="Last fifteen: strong and even." duration="10"/></SteadyState>
            <Cooldown Duration="300" PowerLow="0.75" PowerHigh="0.65"/>
            """,
        ),
    )

    fun all(): List<Workout> = RAW_ZWO.map { ZwoParser.readToInterval(it) }
}
