package com.akto.data_actor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class ClientActorWebSocketUrlTest {

    @Test
    public void connectionUrlGetsTheCapturedQuery() {
        assertEquals("wss://h/socket.io/?sessionId=s&EIO=4&transport=websocket",
                ClientActor.appendQuery("wss://h/socket.io/", "https://h/socket.io/?sessionId=s&EIO=4&transport=websocket"));
        assertEquals("wss://h/socket.io/?EIO=4", ClientActor.appendQuery("wss://h/socket.io/", "/socket.io/?EIO=4"));
    }

    @Test
    public void connectionUrlIsKeptWithoutACapturedQuery() {
        assertEquals("wss://h/ws", ClientActor.appendQuery("wss://h/ws", "/ws"));
        assertEquals("wss://h/ws", ClientActor.appendQuery("wss://h/ws", null));
    }
}
