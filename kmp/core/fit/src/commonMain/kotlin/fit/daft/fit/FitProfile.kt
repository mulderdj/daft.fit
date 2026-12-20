package fit.daft.fit

/**
 * FIT protocol profile subset ported 1:1 from `src/fit/profile.js`:
 * base types, invalid sentinels, enums, messages, and field scaling definitions.
 */
enum class FitBaseType(
    val id: Int,
    val size: Int,
    val invalidLong: Long?,
    val invalidULong: ULong? = null,
    val signed: Boolean = false,
    val isFloat: Boolean = false,
    val isZeroInvalid: Boolean = false,
    val is64Bit: Boolean = false,
) {
    ENUM(id = 0x00, size = 1, invalidLong = 0xFFL),
    SINT8(id = 0x01, size = 1, invalidLong = 0x7FL, signed = true),
    UINT8(id = 0x02, size = 1, invalidLong = 0xFFL),
    SINT16(id = 0x83, size = 2, invalidLong = 0x7FFFL, signed = true),
    UINT16(id = 0x84, size = 2, invalidLong = 0xFFFFL),
    SINT32(id = 0x85, size = 4, invalidLong = 0x7FFF_FFFFL, signed = true),
    UINT32(id = 0x86, size = 4, invalidLong = 0xFFFF_FFFFL),
    STRING(id = 0x07, size = 1, invalidLong = 0L),
    FLOAT32(id = 0x88, size = 4, invalidLong = null, isFloat = true),
    FLOAT64(id = 0x89, size = 8, invalidLong = null, isFloat = true),
    UINT8Z(id = 0x0A, size = 1, invalidLong = 0L, isZeroInvalid = true),
    UINT16Z(id = 0x8B, size = 2, invalidLong = 0L, isZeroInvalid = true),
    UINT32Z(id = 0x8C, size = 4, invalidLong = 0L, isZeroInvalid = true),
    BYTE(id = 0x0D, size = 1, invalidLong = 0xFFL),
    SINT64(id = 0x8E, size = 8, invalidLong = Long.MAX_VALUE, signed = true, is64Bit = true),
    UINT64(id = 0x8F, size = 8, invalidLong = null, invalidULong = ULong.MAX_VALUE, is64Bit = true),
    UINT64Z(id = 0x90, size = 8, invalidLong = null, invalidULong = 0uL, isZeroInvalid = true, is64Bit = true),
}

data class FitEnumType(
    val base: FitBaseType,
    val values: Map<Int, String>,
)

data class FitFieldDef(
    val num: Int,
    val name: String,
    val type: String,
    val base: FitBaseType,
    val scale: Double,
    val offset: Double,
    val enumType: String?,
    val isDate: Boolean,
)

data class FitMesgDef(
    val num: Int,
    val name: String,
    val byNum: Map<Int, FitFieldDef>,
    val byName: Map<String, FitFieldDef>,
)

object FitMesgNum {
    const val FILE_ID: Int = 0
    const val SPORT: Int = 12
    const val SESSION: Int = 18
    const val LAP: Int = 19
    const val RECORD: Int = 20
    const val EVENT: Int = 21
    const val WORKOUT: Int = 26
    const val WORKOUT_STEP: Int = 27
    const val COURSE: Int = 31
    const val ACTIVITY: Int = 34
    const val FILE_CREATOR: Int = 49
    const val HRV: Int = 78
    const val FIELD_DESCRIPTION: Int = 206
    const val DEVELOPER_DATA_ID: Int = 207
}

object FitProfile {
    /** Seconds between Unix epoch (1970-01-01) and FIT epoch (1989-12-31T00:00:00Z). */
    const val FIT_EPOCH_S: Long = 631_065_600L
    const val FIT_EPOCH_MS: Long = FIT_EPOCH_S * 1000L

    const val SEMICIRCLES_PER_DEGREE: Double = 2147483648.0 / 180.0
    const val SINT32_INVALID: Int = 0x7FFF_FFFF
    const val UINT16_INVALID: Int = 0xFFFF

    val BASE_BY_ID: Map<Int, FitBaseType> = FitBaseType.entries.associateBy { it.id and 0x1F }
    private val BASE_BY_NAME: Map<String, FitBaseType> = FitBaseType.entries.associateBy { it.name.lowercase() }

    private fun listMap(vararg names: String): Map<Int, String> = buildMap {
        names.forEachIndexed { idx, n -> if (n.isNotEmpty()) put(idx, n) }
    }

    val TYPES: Map<String, FitEnumType> = mapOf(
        "file" to FitEnumType(
            FitBaseType.ENUM,
            mapOf(
                1 to "device", 2 to "settings", 3 to "sport", 4 to "activity", 5 to "workout",
                6 to "course", 7 to "schedules", 9 to "weight", 10 to "totals", 11 to "goals",
                14 to "blood_pressure", 15 to "monitoring_a", 20 to "activity_summary",
                28 to "monitoring_daily", 32 to "monitoring_b", 34 to "segment",
                35 to "segment_list", 40 to "exd_configuration",
            ),
        ),
        "manufacturer" to FitEnumType(
            FitBaseType.UINT16,
            mapOf(
                1 to "garmin", 2 to "garmin_fr405_antfs", 13 to "dynastream_oem",
                15 to "dynastream", 23 to "suunto", 32 to "wahoo_fitness", 89 to "tacx",
                95 to "stryd", 255 to "development", 260 to "zwift", 265 to "strava",
                289 to "hammerhead", 294 to "coros",
            ),
        ),
        "sport" to FitEnumType(
            FitBaseType.ENUM,
            listMap(
                "generic", "running", "cycling", "transition", "fitness_equipment", "swimming",
                "basketball", "soccer", "tennis", "american_football", "training", "walking",
                "cross_country_skiing", "alpine_skiing", "snowboarding", "rowing", "mountaineering",
                "hiking", "multisport", "paddling", "flying", "e_biking", "motorcycling", "boating",
                "driving", "golf", "hang_gliding", "horseback_riding", "hunting", "fishing",
                "inline_skating", "rock_climbing", "sailing", "ice_skating", "sky_diving",
                "snowshoeing", "snowmobiling", "stand_up_paddleboarding", "surfing", "wakeboarding",
                "water_skiing", "kayaking", "rafting", "windsurfing", "kitesurfing", "tactical",
                "jumpmaster", "boxing", "floor_climbing", "baseball",
            ) + mapOf(
                53 to "diving", 62 to "hiit", 64 to "racket", 65 to "wheelchair_push_walk",
                66 to "wheelchair_push_run", 67 to "meditation", 69 to "disc_golf",
                71 to "cricket", 72 to "rugby", 73 to "hockey", 74 to "lacrosse",
                75 to "volleyball", 76 to "water_tubing", 77 to "wakesurfing",
                80 to "mixed_martial_arts", 82 to "snorkeling", 83 to "dance",
                84 to "jump_rope", 254 to "all",
            ),
        ),
        "sub_sport" to FitEnumType(
            FitBaseType.ENUM,
            listMap(
                "generic", "treadmill", "street", "trail", "track", "spin", "indoor_cycling",
                "road", "mountain", "downhill", "recumbent", "cyclocross", "hand_cycling",
                "track_cycling", "indoor_rowing", "elliptical", "stair_climbing", "lap_swimming",
                "open_water", "flexibility_training", "strength_training", "warm_up", "match",
                "exercise", "challenge", "indoor_skiing", "cardio_training", "indoor_walking",
                "e_bike_fitness", "bmx", "casual_walking", "speed_walking",
                "bike_to_run_transition", "run_to_bike_transition", "swim_to_bike_transition",
                "atv", "motocross", "backcountry", "resort", "rc_drone", "wingsuit", "whitewater",
                "skate_skiing", "yoga", "pilates", "indoor_running", "gravel_cycling",
                "e_bike_mountain", "commuting", "mixed_surface", "navigate", "track_me", "map",
                "single_gas_diving", "multi_gas_diving", "gauge_diving", "apnea_diving",
                "apnea_hunting", "virtual_activity", "obstacle",
            ) + mapOf(254 to "all"),
        ),
        "event" to FitEnumType(
            FitBaseType.ENUM,
            mapOf(
                0 to "timer", 3 to "workout", 4 to "workout_step", 5 to "power_down", 6 to "power_up",
                7 to "off_course", 8 to "session", 9 to "lap", 10 to "course_point", 11 to "battery",
                12 to "virtual_partner_pace", 13 to "hr_high_alert", 14 to "hr_low_alert",
                15 to "speed_high_alert", 16 to "speed_low_alert", 17 to "cad_high_alert",
                18 to "cad_low_alert", 19 to "power_high_alert", 20 to "power_low_alert",
                21 to "recovery_hr", 22 to "battery_low", 23 to "time_duration_alert",
                24 to "distance_duration_alert", 25 to "calorie_duration_alert", 26 to "activity",
                27 to "fitness_equipment", 28 to "length", 32 to "user_marker", 33 to "sport_point",
                36 to "calibration", 42 to "front_gear_change", 43 to "rear_gear_change",
                44 to "rider_position_change", 45 to "elev_high_alert", 46 to "elev_low_alert",
                47 to "comm_timeout",
            ),
        ),
        "event_type" to FitEnumType(
            FitBaseType.ENUM,
            listMap(
                "start", "stop", "consecutive_depreciated", "marker", "stop_all",
                "begin_depreciated", "end_depreciated", "end_all_depreciated",
                "stop_disable", "stop_disable_all",
            ),
        ),
        "lap_trigger" to FitEnumType(
            FitBaseType.ENUM,
            listMap(
                "manual", "time", "distance", "position_start", "position_lap",
                "position_waypoint", "position_marked", "session_end", "fitness_equipment",
            ),
        ),
        "intensity" to FitEnumType(
            FitBaseType.ENUM,
            listMap("active", "rest", "warmup", "cooldown", "recovery", "interval", "other"),
        ),
        "session_trigger" to FitEnumType(
            FitBaseType.ENUM,
            listMap("activity_end", "manual", "auto_multi_sport", "fitness_equipment"),
        ),
        "activity" to FitEnumType(
            FitBaseType.ENUM,
            listMap("manual", "auto_multi_sport"),
        ),
        "wkt_step_duration" to FitEnumType(
            FitBaseType.ENUM,
            listMap(
                "time", "distance", "hr_less_than", "hr_greater_than", "calories", "open",
                "repeat_until_steps_cmplt", "repeat_until_time", "repeat_until_distance",
                "repeat_until_calories", "repeat_until_hr_less_than", "repeat_until_hr_greater_than",
                "repeat_until_power_less_than", "repeat_until_power_greater_than", "power_less_than",
                "power_greater_than", "training_peaks_tss", "repeat_until_power_last_lap_less_than",
                "repeat_until_max_power_last_lap_less_than", "power_3s_less_than",
                "power_10s_less_than", "power_30s_less_than", "power_3s_greater_than",
                "power_10s_greater_than", "power_30s_greater_than", "power_lap_less_than",
                "power_lap_greater_than", "repeat_until_training_peaks_tss", "repetition_time", "reps",
            ),
        ),
        "wkt_step_target" to FitEnumType(
            FitBaseType.ENUM,
            listMap(
                "speed", "heart_rate", "open", "cadence", "power", "grade", "resistance",
                "power_3s", "power_10s", "power_30s", "power_lap", "swim_stroke", "speed_lap",
                "heart_rate_lap",
            ),
        ),
    )

    val ENUM_VALUE: Map<String, Map<String, Int>> = TYPES.mapValues { (_, enumDef) ->
        enumDef.values.entries.associate { (k, v) -> v to k }
    }

    private fun f(num: Int, name: String, type: String, scale: Double = 1.0, offset: Double = 0.0): FitFieldDef {
        val isDate = type == "date_time"
        val enumDef = TYPES[type]
        val base = when {
            isDate -> FitBaseType.UINT32
            enumDef != null -> enumDef.base
            else -> BASE_BY_NAME[type] ?: error("FIT profile: unknown type $type")
        }
        return FitFieldDef(num, name, type, base, scale, offset, if (enumDef != null) type else null, isDate)
    }

    private fun mesg(num: Int, name: String, vararg fields: FitFieldDef): FitMesgDef = FitMesgDef(
        num = num,
        name = name,
        byNum = fields.associateBy { it.num },
        byName = fields.associateBy { it.name },
    )

    private val MESSAGE_LIST: List<FitMesgDef> = listOf(
        mesg(
            FitMesgNum.FILE_ID, "file_id",
            f(0, "type", "file"), f(1, "manufacturer", "manufacturer"), f(2, "product", "uint16"),
            f(3, "serial_number", "uint32z"), f(4, "time_created", "date_time"),
            f(5, "number", "uint16"), f(8, "product_name", "string"),
        ),
        mesg(
            FitMesgNum.FILE_CREATOR, "file_creator",
            f(0, "software_version", "uint16"), f(1, "hardware_version", "uint8"),
        ),
        mesg(
            FitMesgNum.SPORT, "sport",
            f(0, "sport", "sport"), f(1, "sub_sport", "sub_sport"), f(3, "name", "string"),
        ),
        mesg(
            FitMesgNum.EVENT, "event",
            f(253, "timestamp", "date_time"), f(0, "event", "event"), f(1, "event_type", "event_type"),
            f(2, "data16", "uint16"), f(3, "data", "uint32"), f(4, "event_group", "uint8"),
        ),
        mesg(
            FitMesgNum.RECORD, "record",
            f(253, "timestamp", "date_time"), f(0, "position_lat", "sint32"), f(1, "position_long", "sint32"),
            f(2, "altitude", "uint16", 5.0, 500.0), f(3, "heart_rate", "uint8"), f(4, "cadence", "uint8"),
            f(5, "distance", "uint32", 100.0), f(6, "speed", "uint16", 1000.0), f(7, "power", "uint16"),
            f(9, "grade", "sint16", 100.0), f(13, "temperature", "sint8"), f(29, "accumulated_power", "uint32"),
            f(30, "left_right_balance", "uint8"), f(39, "vertical_oscillation", "uint16", 10.0),
            f(40, "stance_time_percent", "uint16", 100.0), f(41, "stance_time", "uint16", 10.0),
            f(53, "fractional_cadence", "uint8", 128.0), f(54, "total_hemoglobin_conc", "uint16", 100.0),
            f(57, "saturated_hemoglobin_percent", "uint16", 10.0), f(73, "enhanced_speed", "uint32", 1000.0),
            f(78, "enhanced_altitude", "uint32", 5.0, 500.0), f(83, "vertical_ratio", "uint16", 100.0),
            f(84, "stance_time_balance", "uint16", 100.0), f(85, "step_length", "uint16", 10.0),
            f(99, "respiration_rate", "uint8"), f(108, "enhanced_respiration_rate", "uint16", 100.0),
            f(139, "core_temperature", "uint16", 100.0),
        ),
        mesg(
            FitMesgNum.LAP, "lap",
            f(254, "message_index", "uint16"), f(253, "timestamp", "date_time"), f(0, "event", "event"),
            f(1, "event_type", "event_type"), f(2, "start_time", "date_time"),
            f(7, "total_elapsed_time", "uint32", 1000.0), f(8, "total_timer_time", "uint32", 1000.0),
            f(9, "total_distance", "uint32", 100.0), f(11, "total_calories", "uint16"),
            f(13, "avg_speed", "uint16", 1000.0), f(14, "max_speed", "uint16", 1000.0),
            f(15, "avg_heart_rate", "uint8"), f(16, "max_heart_rate", "uint8"),
            f(17, "avg_cadence", "uint8"), f(18, "max_cadence", "uint8"),
            f(19, "avg_power", "uint16"), f(20, "max_power", "uint16"),
            f(23, "intensity", "intensity"), f(24, "lap_trigger", "lap_trigger"), f(25, "sport", "sport"),
            f(26, "event_group", "uint8"), f(33, "normalized_power", "uint16"), f(39, "sub_sport", "sub_sport"),
            f(84, "avg_total_hemoglobin_conc", "uint16", 100.0), f(87, "avg_saturated_hemoglobin_percent", "uint16", 10.0),
            f(110, "enhanced_avg_speed", "uint32", 1000.0), f(111, "enhanced_max_speed", "uint32", 1000.0),
            f(158, "avg_core_temperature", "uint16", 100.0), f(160, "max_core_temperature", "uint16", 100.0),
        ),
        mesg(
            FitMesgNum.SESSION, "session",
            f(254, "message_index", "uint16"), f(253, "timestamp", "date_time"), f(0, "event", "event"),
            f(1, "event_type", "event_type"), f(2, "start_time", "date_time"), f(5, "sport", "sport"),
            f(6, "sub_sport", "sub_sport"), f(7, "total_elapsed_time", "uint32", 1000.0),
            f(8, "total_timer_time", "uint32", 1000.0), f(9, "total_distance", "uint32", 100.0),
            f(11, "total_calories", "uint16"), f(14, "avg_speed", "uint16", 1000.0),
            f(15, "max_speed", "uint16", 1000.0), f(16, "avg_heart_rate", "uint8"),
            f(17, "max_heart_rate", "uint8"), f(18, "avg_cadence", "uint8"), f(19, "max_cadence", "uint8"),
            f(20, "avg_power", "uint16"), f(21, "max_power", "uint16"), f(25, "first_lap_index", "uint16"),
            f(26, "num_laps", "uint16"), f(27, "event_group", "uint8"), f(28, "trigger", "session_trigger"),
            f(34, "normalized_power", "uint16"), f(35, "training_stress_score", "uint16", 10.0),
            f(36, "intensity_factor", "uint16", 1000.0), f(45, "threshold_power", "uint16"),
            f(95, "avg_total_hemoglobin_conc", "uint16", 100.0), f(98, "avg_saturated_hemoglobin_percent", "uint16", 10.0),
            f(124, "enhanced_avg_speed", "uint32", 1000.0), f(125, "enhanced_max_speed", "uint32", 1000.0),
            f(208, "avg_core_temperature", "uint16", 100.0), f(210, "max_core_temperature", "uint16", 100.0),
        ),
        mesg(
            FitMesgNum.ACTIVITY, "activity",
            f(253, "timestamp", "date_time"), f(0, "total_timer_time", "uint32", 1000.0),
            f(1, "num_sessions", "uint16"), f(2, "type", "activity"), f(3, "event", "event"),
            f(4, "event_type", "event_type"), f(5, "local_timestamp", "uint32"), f(6, "event_group", "uint8"),
        ),
        mesg(FitMesgNum.HRV, "hrv", f(0, "time", "uint16", 1000.0)),
        mesg(
            FitMesgNum.WORKOUT, "workout",
            f(4, "sport", "sport"), f(5, "capabilities", "uint32z"), f(6, "num_valid_steps", "uint16"),
            f(8, "wkt_name", "string"), f(11, "sub_sport", "sub_sport"), f(17, "wkt_description", "string"),
        ),
        mesg(
            FitMesgNum.WORKOUT_STEP, "workout_step",
            f(254, "message_index", "uint16"), f(0, "wkt_step_name", "string"),
            f(1, "duration_type", "wkt_step_duration"), f(2, "duration_value", "uint32"),
            f(3, "target_type", "wkt_step_target"), f(4, "target_value", "uint32"),
            f(5, "custom_target_value_low", "uint32"), f(6, "custom_target_value_high", "uint32"),
            f(7, "intensity", "intensity"), f(8, "notes", "string"),
            f(19, "secondary_target_type", "wkt_step_target"), f(20, "secondary_target_value", "uint32"),
            f(21, "secondary_custom_target_value_low", "uint32"),
            f(22, "secondary_custom_target_value_high", "uint32"),
        ),
        mesg(
            FitMesgNum.COURSE, "course",
            f(4, "sport", "sport"), f(5, "name", "string"),
            f(6, "capabilities", "uint32z"), f(7, "sub_sport", "sub_sport"),
        ),
        mesg(
            FitMesgNum.FIELD_DESCRIPTION, "field_description",
            f(0, "developer_data_index", "uint8"), f(1, "field_definition_number", "uint8"),
            f(2, "fit_base_type_id", "uint8"), f(3, "field_name", "string"), f(4, "array", "uint8"),
            f(6, "scale", "uint8"), f(7, "offset", "sint8"), f(8, "units", "string"),
            f(14, "native_mesg_num", "uint16"), f(15, "native_field_num", "uint8"),
        ),
        mesg(
            FitMesgNum.DEVELOPER_DATA_ID, "developer_data_id",
            f(0, "developer_id", "byte"), f(1, "application_id", "byte"),
            f(2, "manufacturer_id", "manufacturer"), f(3, "developer_data_index", "uint8"),
            f(4, "application_version", "uint32"),
        ),
    )

    val MESG_BY_NUM: Map<Int, FitMesgDef> = MESSAGE_LIST.associateBy { it.num }
    val MESG_BY_NAME: Map<String, Int> = MESSAGE_LIST.associate { it.name to it.num }
}
