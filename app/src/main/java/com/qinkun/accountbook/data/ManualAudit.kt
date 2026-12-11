package com.qinkun.accountbook.data

/**
 * 手动操作审计日志的统一格式。
 *
 * 约定：sourceApp = "手动操作"、title 以「手动」开头 —— 和自动采集的记录区分开；
 * text 存人话摘要（App 里能读），reason 存结构化 JSON（供脚本分析）。
 * 拆分 / 合并在 DAO 事务里直接写这条日志，账目改了日志一定在。
 */
object ManualAudit {
    const val SOURCE = "手动操作"

    fun log(action: String, before: Transaction?, after: Transaction?, at: Long, extra: String = ""): CaptureLog {
        val ref = after ?: before ?: error("审计日志至少要有一侧账目")
        val human = buildString {
            append(action)
            before?.let { append(" 原：").append(describe(it)) }
            after?.let { append(" 新：").append(describe(it)) }
            if (extra.isNotBlank()) append(" · ").append(extra)
        }
        val json = """{"action":"$action","before":${json(before)},"after":${json(after)}}"""
        return CaptureLog(
            at = at, sourceApp = SOURCE, title = "手动$action ${ref.sourceApp}",
            text = human.take(800), success = true, reason = json.take(900),
            amountCents = ref.amountCents,
        )
    }

    private fun describe(tx: Transaction): String = buildString {
        append(String.format("%.2f", tx.amountCents / 100.0))
        append(' ').append(tx.type).append('/').append(tx.category)
        if (tx.merchant.isNotBlank()) append(' ').append(tx.merchant)
        if (tx.note.isNotBlank()) append(" · ").append(tx.note)
        append(" #").append(tx.id)
    }

    private fun json(tx: Transaction?): String {
        if (tx == null) return "null"
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "'").replace('\n', ' ')
        return """{"id":${tx.id},"amountCents":${tx.amountCents},"type":"${tx.type}",""" +
            """"category":"${esc(tx.category)}","merchant":"${esc(tx.merchant)}",""" +
            """"sourceApp":"${esc(tx.sourceApp)}","note":"${esc(tx.note)}","occurredAt":${tx.occurredAt}}"""
    }
}
