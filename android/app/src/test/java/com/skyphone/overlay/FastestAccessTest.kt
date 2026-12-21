package com.skyphone.overlay

import com.skyphone.overlay.net.Credentials
import com.skyphone.overlay.net.Eligibility
import com.skyphone.overlay.net.FastestAccess
import com.skyphone.overlay.net.PlanLookup
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FastestAccessTest {
    private val account = Credentials("fixture", null, "a", 0, "promax", null)
    private val ack = FastestAccess.accountKey(account)
    private var clock = 1000L
    private val access = FastestAccess { clock }

    @Test fun onlyExplicitOfficialSkuOnSelectedAccountCanPass() {
        for (plan in listOf("free", "pro", "prolite", "plus", "business")) {
            val result = PlanLookup.resolve("a") {
                JSONObject().put("account_id", "a").put("name", "ChatGPT Pro Max").put("plan_type", plan)
            }
            assertEquals(Eligibility.OTHER, result)
            assertNull(access.issue(account, result, ack))
        }
        for (plan in listOf("", "pro_max", "pro-max", "Pro Max", "pro-500", "unknown")) {
            assertEquals(Eligibility.UNKNOWN, PlanLookup.resolve("a") {
                JSONObject().put("account_id", "a").put("plan_type", plan)
            })
        }
        assertEquals(Eligibility.MAX, PlanLookup.resolve("a") {
            JSONObject("""{"account_id":"a","plan_type":"promax"}""")
        })
    }

    @Test fun unknownUsageRefreshesInventoryAndMatchesAccountInsteadOfFirstEntry() {
        val calls = mutableListOf<String>()
        val result = PlanLookup.resolve("a") {
            calls.add(it)
            if (it == "usage") JSONObject("""{"plan_type":"pro"}""")
            else JSONObject("""{"accounts":[{"id":"b","plan_type":"free"},{"id":"a","plan_type":"promax"}]}""")
        }
        assertEquals(listOf("usage", "accounts/check"), calls)
        assertEquals(Eligibility.MAX, result)
        assertEquals(Eligibility.OTHER, PlanLookup.resolve("a") {
            JSONObject("""{"accounts":{"key":{"account":{"account_id":"a","plan_type":"pro"}}}}""")
        })
    }

    @Test fun wrongWorkspaceOrAmbiguousResponsesCannotGrantAccess() {
        for (payload in listOf(
            """{"account_id":"b","plan_type":"promax"}""",
            """{"plan_type":"promax","name":"promax"}""",
            """{"accounts":[{"id":"a","plan_type":"promax","is_deactivated":true}]}""",
            """{"accounts":[{"id":"a","plan_type":"promax"},{"id":"a","plan_type":"pro"}]}""",
            """{"accounts":{"a":{"account":{"account_id":"a","plan_type":"promax"},"can_access_with_session":false}}}""",
        )) assertEquals(Eligibility.UNKNOWN, PlanLookup.resolve("a") { JSONObject(payload) })
        assertEquals(Eligibility.UNKNOWN, PlanLookup.resolve("a") { null })
    }

    @Test fun serviceRequiresFreshReceiptAndNoticeForSameLogin() {
        assertFalse(access.consume(account, null, ack))
        assertNull(access.issue(account, Eligibility.UNKNOWN, ack))
        assertNull(access.issue(account, Eligibility.MAX, null))
        val other = account.copy(accountId = "b")
        assertNull(access.issue(other, Eligibility.MAX, ack))
        fun issue() = requireNotNull(access.issue(account, Eligibility.MAX, ack))
        assertFalse(access.consume(other, issue(), FastestAccess.accountKey(other)))
        assertFalse(access.consume(account.copy(accessToken = "different"), issue(), ack))
        assertFalse(access.consume(account, issue(), null))
        val stale = issue()
        clock += 90_001
        assertFalse(access.consume(account, stale, ack))
        val fresh = issue()
        assertTrue(access.consume(account, fresh, ack))
        assertFalse(access.consume(account, fresh, ack))
    }

    @Test fun retryAfterUpgradeAndDeclineAfterDowngradeDoNotTrustLocalPlan() {
        val creds = account.copy(planType = "free")
        fun check(plan: String) = access.issue(creds, PlanLookup.resolve("a") {
            JSONObject().put("account_id", "a").put("plan_type", plan)
        }, ack)
        assertNull(check("pro"))
        val upgraded = check("promax")
        assertTrue(access.consume(creds, upgraded, ack))
        assertNull(check("plus"))
        assertFalse(access.consume(creds, upgraded, ack))
    }
}
