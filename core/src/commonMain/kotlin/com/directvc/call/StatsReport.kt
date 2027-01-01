package com.directvc.call

/** WebRTC's standard statistics. Both apps' libraries report the same names and values. */
class StatsReport(val statsMap: Map<String, Stats>)

class Stats(val type: String, val id: String, val members: Map<String, Any?>)
