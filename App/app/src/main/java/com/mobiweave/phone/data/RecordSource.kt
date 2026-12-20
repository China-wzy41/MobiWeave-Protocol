package com.mobiweave.phone.data

/** UNKNOWN 仅供内部保留旧数据，不作为日志 V1 的来源值输出。 */
enum class RecordSource(val clockBasis: String?) {
    REAL("node_session"),
    SIM("simulation_run"),
    UNKNOWN(null);

    companion object {
        fun fromStorage(value: String?): RecordSource =
            entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}
