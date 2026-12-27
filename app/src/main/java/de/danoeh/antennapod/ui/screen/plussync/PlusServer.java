package de.danoeh.antennapod.ui.screen.plussync;

import androidx.annotation.NonNull;
import androidx.core.util.Consumer;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import de.danoeh.antennapod.net.common.AntennapodHttpClient;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import org.apache.commons.io.FileUtils;
import org.json.JSONException;
import org.json.JSONObject;

final class PlusServer {
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private PlusServer() {
    }

    static String normalizeServer(String input) {
        String server = input.trim();
        while (server.endsWith("/")) {
            server = server.substring(0, server.length() - 1);
        }
        if (!server.startsWith("http://") && !server.startsWith("https://")) {
            server = "https://" + server;
        }
        return server;
    }

    private static OkHttpClient client() {
        return AntennapodHttpClient.getHttpClient().newBuilder()
                .readTimeout(3, TimeUnit.MINUTES)
                .writeTimeout(3, TimeUnit.MINUTES)
                .build();
    }

    static JSONObject post(String server, String token, String path, JSONObject body)
            throws IOException, JSONException {
        Request.Builder request = new Request.Builder()
                .url(server + path)
                .post(RequestBody.create(body.toString(), JSON));
        return execute(request, token);
    }

    static JSONObject upload(String server, String token, String path, File file, Consumer<Call> onCall)
            throws IOException, JSONException {
        RequestBody body = new RequestBody() {
            @Override
            public MediaType contentType() {
                return MediaType.parse("application/gzip");
            }

            @Override
            public void writeTo(@NonNull BufferedSink sink) throws IOException {
                GZIPOutputStream gzip = new GZIPOutputStream(sink.outputStream());
                FileUtils.copyFile(file, gzip);
                gzip.finish();
            }
        };
        Call call = client().newCall(new Request.Builder().url(server + path).post(body)
                .header("Authorization", "Bearer " + token).build());
        onCall.accept(call);
        return execute(call);
    }

    static JSONObject get(String server, String token, String path, int timeoutSeconds)
            throws IOException, JSONException {
        Request.Builder request = new Request.Builder().url(server + path).get();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        OkHttpClient client = AntennapodHttpClient.getHttpClient().newBuilder()
                .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .build();
        try (Response response = client.newCall(request.build()).execute()) {
            ResponseBody body = response.body();
            String text = body != null ? body.string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code());
            }
            return text.isEmpty() ? new JSONObject() : new JSONObject(text);
        }
    }

    static JSONObject delete(String server, String token, String path) throws IOException, JSONException {
        return execute(new Request.Builder().url(server + path).delete(), token);
    }

    private static JSONObject execute(Request.Builder request, String token) throws IOException, JSONException {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return execute(client().newCall(request.build()));
    }

    private static JSONObject execute(Call call) throws IOException, JSONException {
        try (Response response = call.execute()) {
            ResponseBody responseBody = response.body();
            String text = responseBody != null ? responseBody.string() : "";
            JSONObject json;
            try {
                json = text.isEmpty() ? new JSONObject() : new JSONObject(text);
            } catch (JSONException e) {
                json = new JSONObject();
            }
            if (!response.isSuccessful()) {
                String error = json.optString("error", "");
                throw new IOException(error.isEmpty() ? "HTTP " + response.code() : error);
            }
            return json;
        }
    }
}
