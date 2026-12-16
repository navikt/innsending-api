package no.nav.soknad.innsending.utils

import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.CounterSnapshot
import io.prometheus.metrics.model.snapshots.HistogramSnapshot
import io.prometheus.metrics.model.snapshots.Labels
import io.prometheus.metrics.model.snapshots.MetricSnapshot

fun PrometheusRegistry.histogramCount(name: String, vararg labels: Pair<String, String>): Long =
	snapshot<HistogramSnapshot>(name).dataPoints.firstOrNull { it.labels.hasAll(labels) }?.count ?: 0

fun PrometheusRegistry.counterValue(name: String, vararg labels: Pair<String, String>): Double =
	snapshot<CounterSnapshot>(name).dataPoints.firstOrNull { it.labels.hasAll(labels) }?.value ?: 0.0

inline fun <reified T : MetricSnapshot> PrometheusRegistry.snapshot(name: String): T =
	scrape().filterIsInstance<T>().single { it.metadata.name == name }

private fun Labels.hasAll(expected: Array<out Pair<String, String>>) =
	expected.all { (key, value) -> get(key) == value }
