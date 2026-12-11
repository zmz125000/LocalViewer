package com.hippo.ehviewer.alist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudDriveAuthorizationTest {
    @Test
    fun matchesQrDriversAndAliyunVariant() {
        val aliyun = AlistDriverInfo(config = AlistDriverConfig(name = "AliyundriveOpen"))
        val cloud115 = AlistDriverInfo(config = AlistDriverConfig(name = "115 Cloud"))
        val open115 = AlistDriverInfo(config = AlistDriverConfig(name = "115 Open"))
        assertEquals(CloudDriveAuthorization.Aliyun, aliyun.automaticAuthorization(emptyMap()))
        assertEquals(CloudDriveAuthorization.AliyunTv, aliyun.automaticAuthorization(mapOf("alipan_type" to "alipanTV")))
        assertEquals(CloudDriveAuthorization.Cloud115, cloud115.automaticAuthorization(emptyMap()))
        assertNull(open115.automaticAuthorization(emptyMap()))
    }

    @Test
    fun usesTheMatchingAliyunRefreshConfiguration() {
        val openList = AlistDriverInfo(
            additional = listOf(
                AlistDriverItem(name = "api_url_address"),
                AlistDriverItem(name = "use_online_api"),
            ),
        )
        val aList = AlistDriverInfo(
            additional = listOf(
                AlistDriverItem(name = "oauth_token_url"),
                AlistDriverItem(name = "client_id"),
            ),
        )
        assertEquals(
            mapOf("refresh_token" to "example", "api_url_address" to "https://api.oplist.org/alicloud/renewapi", "use_online_api" to "true"),
            CloudDriveAuthorization.Aliyun.credentials("example", openList),
        )
        assertEquals(
            mapOf("refresh_token" to "example", "oauth_token_url" to "https://api.oplist.org/alicloud/renewapi", "client_id" to ""),
            CloudDriveAuthorization.Aliyun.credentials("example", aList),
        )
    }

    @Test
    fun qrResultsOnlyImportConfirmedCredentials() {
        assertEquals(
            CloudDriveQrResult.Progress(CloudDriveQrStatus.Waiting),
            aliyunQrResult(401, """{"text":"Login failed:WaitLogin"}"""),
        )
        assertEquals(CloudDriveQrResult.Progress(CloudDriveQrStatus.Waiting), aliyunQrResult(202, """{"text":"Waiting"}"""))
        assertEquals(CloudDriveQrResult.Authorized("example"), aliyunQrResult(200, """{"refresh_token":"example"}"""))
        assertEquals(CloudDriveQrResult.Progress(CloudDriveQrStatus.Failed), aliyunQrResult(200, """{"refresh_token":""}"""))
        assertEquals(CloudDriveQrResult.Progress(CloudDriveQrStatus.Scanned), cloud115QrResult("1", "example"))
        assertEquals(CloudDriveQrResult.Authorized("example"), cloud115QrResult("2", "example"))
        assertEquals(CloudDriveQrResult.Progress(CloudDriveQrStatus.Expired), cloud115QrResult("-1", "example"))
        assertEquals(CloudDriveQrResult.Progress(CloudDriveQrStatus.Failed), cloud115QrResult("-2", "example"))
    }

    @Test
    fun direct115LongPollKeepsWaitingForAHeartbeat() {
        assertEquals(
            CloudDriveQrResult.Progress(CloudDriveQrStatus.Waiting),
            cloud115ProviderQrResult("""{"state":1,"code":0,"data":null}""", "example"),
        )
        assertEquals(
            CloudDriveQrResult.Authorized("example"),
            cloud115ProviderQrResult("""{"state":1,"code":0,"data":{"status":2}}""", "example"),
        )
    }
}
