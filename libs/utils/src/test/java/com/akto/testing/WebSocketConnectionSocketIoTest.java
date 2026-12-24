package com.akto.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeoutException;
import okhttp3.WebSocket;
import org.junit.jupiter.api.Test;

public class WebSocketConnectionSocketIoTest {

    private static WebSocketConnection open(String url, WebSocket socket) {
        WebSocketConnection connection = new WebSocketConnection(url, Collections.emptyMap(), "test");
        connection.onOpen(socket);
        return connection;
    }

    @Test
    public void connectsAndAnswersPingsWithoutTreatingThemAsReplies() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        WebSocketConnection connection = open("wss://host/socket.io/?EIO=4&transport=websocket", socket);
        assertThrows(TimeoutException.class, () -> connection.waitForConnection(20));

        connection.onMessage("0{\"sid\":\"a\"}");
        verify(socket).send("40");
        connection.onMessage("40{\"sid\":\"b\"}");
        connection.waitForConnection(20);

        connection.onMessage("2");
        verify(socket).send("3");
        connection.onMessage("42[\"output\",{}]");
        assertEquals(Arrays.asList("42[\"output\",{}]"), connection.collectReplies(1000, 10));
    }

    @Test
    public void refusedConnectFailsAtOnce() {
        WebSocket socket = mock(WebSocket.class);
        WebSocketConnection connection = open("wss://host/socket.io/?EIO=4", socket);
        connection.onMessage("44{\"message\":\"no\"}");
        assertThrows(WebSocketConnection.ClosedException.class, () -> connection.waitForConnection(1000));
    }

    @Test
    public void otherWebSocketsKeepEveryFrame() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        WebSocketConnection connection = open("wss://host/ws", socket);
        connection.waitForConnection(20);
        connection.onMessage("2");
        verify(socket, never()).send(anyString());
        assertEquals(Arrays.asList("2"), connection.collectReplies(1000, 10));
    }

    @Test
    public void reservedCloseCodeIsNotEchoed() {
        WebSocket socket = mock(WebSocket.class);
        WebSocketConnection connection = open("wss://host/ws", socket);
        connection.onClosing(socket, 1005, "");
        verify(socket).close(1000, null);
        assertEquals(1005, connection.getCloseCode());
    }

    @Test
    public void ordinaryCloseCodeIsEchoed() {
        WebSocket socket = mock(WebSocket.class);
        open("wss://host/ws", socket).onClosing(socket, 1008, "policy");
        verify(socket).close(1008, null);
    }

    @Test
    public void savedEventIsSentAsAnEventPacketAndADisconnectIsNotAReply() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        when(socket.send(anyString())).thenReturn(true);
        WebSocketConnection connection = open("wss://h/socket.io/?EIO=4&transport=websocket", socket);
        connection.onMessage("40{}");
        connection.sendMessage("[\"processInput\",{}]");
        verify(socket).send("42[\"processInput\",{}]");
        connection.onMessage("41");
        assertThrows(WebSocketConnection.ClosedException.class, () -> connection.collectReplies(1000, 10));
    }

    @Test
    public void socketIoIsRecognisedByItsRequiredUrlParameterOnly() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        WebSocketConnection connection = open("wss://h/socket.io/", socket);
        connection.waitForConnection(20);
        connection.onMessage("0{}");
        verify(socket, never()).send(anyString());
    }
}
