package com.dallay.onyx.engine

import kotlin.time.Clock
import kotlinx.datetime.TimeZone

/** Expands the ZK ID and its optional template against one captured local timestamp. */
class ZkPrefixerProcessor(
    clock: Clock = Clock.System,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val instant = clock.now()
    private val processor = TemplateProcessor(
        clock = object : Clock {
            override fun now() = instant
        },
        timeZone = timeZone,
    )

    fun prefix(config: ZkPrefixerConfig, templatesConfig: TemplatesConfig): String =
        processor.expand("{{date:${config.format}}}", title = "", config = templatesConfig)

    fun expandTemplate(template: String, title: String, config: TemplatesConfig): String =
        processor.expand(template, title, config)
}

/** Adds the first free numeric suffix when a generated prefix already names a vault note. */
fun uniqueZkPrefix(prefix: String, existingPaths: Set<String>): String {
    val occupied = existingPaths
        .map { it.substringAfterLast('/').substringBeforeLast('.').lowercase() }
        .toSet()
    var candidate = prefix
    var suffix = 1
    while (candidate.lowercase() in occupied) {
        candidate = "$prefix-${suffix++}"
    }
    return candidate
}