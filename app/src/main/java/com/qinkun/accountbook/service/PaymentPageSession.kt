package com.qinkun.accountbook.service

import java.util.UUID
import com.qinkun.accountbook.data.TwinRules

/** One observed result-page visit. Text, amount, merchant and elapsed time are not page identities. */
internal class PaymentPageSession {
    internal class Ticket(val amountCents: Long?, val type: com.qinkun.accountbook.data.TxType?, val eventId: String = "page:${UUID.randomUUID()}") {
        var inFlight = false
        var committed = false
        var orders: Set<String> = emptySet()
        var savedOrders: Set<String> = emptySet()
    }
    private var app: String? = null
    private var current: Ticket? = null

    @Synchronized fun observeApp(pkg: String) {
        if (app != pkg) { app = pkg; current = null }
    }
    @Synchronized fun leave() { app = null; current = null }
    @Synchronized fun leavePage(pkg: String) {
        if (app == pkg) current = null
    }
    @Synchronized fun begin(pkg: String, orders: Set<String>, amountCents: Long? = null, type: com.qinkun.accountbook.data.TxType? = null): Ticket? {
        observeApp(pkg)
        var page = current
        if (page == null || TwinRules.conflictingOrderKeys(page.orders, orders) ||
            (page.amountCents != amountCents || page.type != type)) {
            page = Ticket(amountCents, type)
            current = page
        }
        if (orders.isNotEmpty()) page.orders = page.orders + orders
        if (page.inFlight || (page.committed && page.savedOrders.containsAll(page.orders))) return null
        page.inFlight = true
        return page
    }
    @Synchronized fun ordersToSave(ticket: Ticket): Set<String> = ticket.orders

    /** Returns true while newly observed evidence still needs to be committed. */
    @Synchronized fun finish(ticket: Ticket, committed: Boolean, savedOrders: Set<String> = emptySet()): Boolean {
        if (committed) {
            ticket.committed = true
            ticket.savedOrders = ticket.savedOrders + savedOrders
        }
        val more = committed && !ticket.savedOrders.containsAll(ticket.orders)
        ticket.inFlight = more
        return more
    }
    @Synchronized fun fail(ticket: Ticket) { ticket.inFlight = false }
}
