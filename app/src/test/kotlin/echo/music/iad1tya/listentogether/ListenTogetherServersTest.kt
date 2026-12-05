package echo.music.iad1tya.listentogether

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherServersTest {

  @Test
  fun parseServerParsesAllFieldsFromValidJson() {
    val json =
      """
      {
        "name": "Custom Sync",
        "serverUrl": "wss://sync.example.com/ws",
        "region": "EU-West"
      }
      """
        .trimIndent()

    val server = ListenTogetherServers.parseServer(json)

    assertNotNull(server)
    assertEquals("Custom Sync", server?.name)
    assertEquals("wss://sync.example.com/ws", server?.url)
    assertEquals("EU-West", server?.location)
    assertEquals("", server?.operator)
  }

  @Test
  fun parseServerUsesDefaultsWhenFieldsAreMissingNullOrBlank() {
    val missingFields = ListenTogetherServers.parseServer("{}")
    assertNotNull(missingFields)
    assertEquals("Muse Sync Server", missingFields?.name)
    assertEquals("wss://devilmi-vivi-music-listen-together.hf.space/ws", missingFields?.url)
    assertEquals("Global", missingFields?.location)

    val nullAndBlankFields =
      ListenTogetherServers.parseServer(
        """{"name": null, "serverUrl": "   ", "region": ""}""",
      )
    assertNotNull(nullAndBlankFields)
    assertEquals("Muse Sync Server", nullAndBlankFields?.name)
    assertEquals("wss://devilmi-vivi-music-listen-together.hf.space/ws", nullAndBlankFields?.url)
    assertEquals("Global", nullAndBlankFields?.location)

    val legacyMetroServer =
      ListenTogetherServers.parseServer(
        """{"name": "Metrolist", "serverUrl": "wss://metroserverx.meowery.eu/ws", "region": "Poland"}""",
      )
    assertNotNull(legacyMetroServer)
    assertEquals(
      "wss://devilmi-vivi-music-listen-together.hf.space/ws",
      legacyMetroServer?.url,
    )
  }

  @Test
  fun parseServerReturnsNullForInvalidOrEmptyJson() {
    assertNull(ListenTogetherServers.parseServer(""))
    assertNull(ListenTogetherServers.parseServer("   "))
    assertNull(ListenTogetherServers.parseServer("not-json"))
    assertNull(ListenTogetherServers.parseServer("[]"))
  }

  @Test
  fun fetchServerParsesSuccessResponseAndClosesBody() {
    val bodyClosed = AtomicBoolean(false)
    val client =
      mockClient(
        code = 200,
        body = """{"name":"Test Node","serverUrl":"wss://node.test/ws","region":"US"}""",
        onClose = { bodyClosed.set(true) },
      )

    val server = ListenTogetherServers.fetchServer(client = client, url = "https://example.com/s.json")

    assertNotNull(server)
    assertEquals("Test Node", server?.name)
    assertEquals("wss://node.test/ws", server?.url)
    assertEquals("US", server?.location)
    assertTrue("HTTP ResponseBody must be closed after use", bodyClosed.get())
  }

  @Test
  fun fetchServerReturnsNullOnHttpErrorAndClosesBody() {
    val bodyClosed = AtomicBoolean(false)
    val client =
      mockClient(
        code = 503,
        body = "Service Unavailable",
        onClose = { bodyClosed.set(true) },
      )

    val server = ListenTogetherServers.fetchServer(client = client, url = "https://example.com/s.json")

    assertNull(server)
    assertTrue("HTTP ResponseBody must be closed even on non-2xx responses", bodyClosed.get())
  }

  @Test
  fun storeStartsWithFallbackAndUpdatesOnSuccessfulRefresh() = runTest {
    val remoteServer =
      ListenTogetherServer(
        name = "Remote Sync",
        url = "wss://remote.example.com/ws",
        location = "Global",
        operator = "",
      )
    val store = ListenTogetherServerStore(fetcher = { remoteServer })

    assertEquals(ListenTogetherServers.FALLBACK_SERVERS, store.servers)
    assertEquals(ListenTogetherServers.PRIMARY_SYNC_SERVER_URL, store.defaultServerUrl)
    assertNotNull(store.findByUrl(ListenTogetherServers.PRIMARY_SYNC_SERVER_URL))
    assertNull(store.findByUrl("wss://unknown.example.com/ws"))

    store.refresh()

    assertEquals(listOf(remoteServer), store.serversFlow.value)
    assertEquals("wss://remote.example.com/ws", store.defaultServerUrl)
    assertEquals(remoteServer, store.findByUrl("wss://remote.example.com/ws"))
  }

  @Test
  fun storeRetainsFallbackWhenRefreshFailsOrReturnsNull() = runTest {
    val throwingStore = ListenTogetherServerStore(fetcher = { throw IOException("network down") })
    throwingStore.refresh()
    assertEquals(ListenTogetherServers.FALLBACK_SERVERS, throwingStore.servers)

    val nullStore = ListenTogetherServerStore(fetcher = { null })
    nullStore.refresh()
    assertEquals(ListenTogetherServers.FALLBACK_SERVERS, nullStore.servers)
  }

  @Test(expected = CancellationException::class)
  fun storeRethrowsCancellationExceptionOnRefresh() = runTest {
    val store = ListenTogetherServerStore(fetcher = { throw CancellationException("cancelled") })
    store.refresh()
  }

  private fun mockClient(code: Int, body: String, onClose: () -> Unit): OkHttpClient {
    return OkHttpClient.Builder()
      .addInterceptor { chain ->
        val delegate = body.toResponseBody("application/json".toMediaType())
        val trackingBody =
          object : ResponseBody() {
            override fun contentType() = delegate.contentType()

            override fun contentLength() = delegate.contentLength()

            override fun source(): BufferedSource = delegate.source()

            override fun close() {
              onClose()
              delegate.close()
            }
          }
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(code)
          .message(if (code in 200..299) "OK" else "Error")
          .body(trackingBody)
          .build()
      }
      .build()
  }
}
