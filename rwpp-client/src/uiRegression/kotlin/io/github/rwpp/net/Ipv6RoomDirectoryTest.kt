package io.github.rwpp.net

import com.eclipsesource.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Ipv6RoomDirectoryTest {
    @Test
    fun theLiveListUsesBracketedPublicEndpoints() {
        val rooms = Ipv6RoomDirectory.parseList(Json.parse("""
            {"type":"rooms","rooms":[
              {"id":"live","ipv6":"240e:100::50","port":6123,"version":176,"name":"Room",
               "map":"Crossing","players":2,"maxPlayers":8,"password":true},
              {"id":"wrong","ipv6":"198.51.100.1","port":6123,"version":176,"name":"IPv4",
               "map":"Crossing","players":2,"maxPlayers":8,"password":false},
              {"id":"link","ipv6":"fe80::50","port":6123,"version":176,"name":"Local",
               "map":"Crossing","players":2,"maxPlayers":8,"password":false},
              {"id":"rcn","relayRoom":"R12345","version":176,"name":"Relay","players":1,"maxPlayers":10},
              {"id":"bad-relay","relayRoom":"Rnewupp10","version":176,"name":"Invalid","players":1,"maxPlayers":10}
            ]}
        """.trimIndent()).asObject()).orEmpty()
        assertEquals(listOf("[240e:100::50]:6123", "R12345"), rooms.map { it.addressProvider() })
        assertTrue(rooms.first().requiredPassword)
        assertEquals("RWPP 列表", Ipv6RoomDirectory.config().name)
        assertTrue(Ipv6RoomDirectory.matches(Ipv6RoomDirectory.config()))
    }
}
