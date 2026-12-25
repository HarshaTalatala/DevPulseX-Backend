package com.devpulsex.integration.trello;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import com.devpulsex.exception.TrelloApiException;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Trello REST calls on behalf of one user. The token travels in a header, never in the URL,
 * so it cannot end up in logs or error messages.
 */
@Component
public class TrelloClient {

    private static final Logger log = LoggerFactory.getLogger(TrelloClient.class);
    private static final int MAX_ATTEMPTS = 3;

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String apiKey;

    public TrelloClient(@Value("${trello.api.base-url}") String baseUrl, @Value("${trello.api.key}") String apiKey) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(5_000);
        requestFactory.setReadTimeout(15_000);
        this.restTemplate = new RestTemplate(requestFactory);
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
    }

    public JsonNode getMemberProfile(String token) {
        return get("/members/me?fields=id,username,fullName", token);
    }

    public JsonNode getBoards(String token) {
        return get("/members/me/boards?filter=open&fields=id,name,url", token);
    }

    /** The board with its open lists, the cards on them and its members, in a single request. */
    public JsonNode getBoard(String boardId, String token) {
        return get("/boards/" + requireId(boardId) + "?fields=id,name,url"
                + "&lists=open&list_fields=id,name,pos"
                + "&cards=visible&card_fields=id,name,desc,idList,idMembers,labels,pos"
                + "&members=all&member_fields=id,fullName,username", token);
    }

    public JsonNode getLists(String boardId, String token) {
        return get("/boards/" + requireId(boardId) + "/lists", token);
    }

    public JsonNode getCards(String listId, String token) {
        return get("/lists/" + requireId(listId) + "/cards", token);
    }

    public void revokeToken(String token) {
        restTemplate.exchange(baseUrl + "/tokens/{token}", HttpMethod.DELETE, request(token), String.class, token);
    }

    /** Ids go into the URL path, so anything but a plain Trello id is refused. */
    private static String requireId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9]+")) {
            throw new IllegalArgumentException("Invalid Trello id");
        }
        return id;
    }

    private HttpEntity<Void> request(String token) {
        if (!token.matches("[A-Za-z0-9._=-]+")) {
            throw new IllegalArgumentException("Invalid Trello token. Please re-link your Trello account.");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION,
                "OAuth oauth_consumer_key=\"" + apiKey + "\", oauth_token=\"" + token + "\"");
        return new HttpEntity<>(headers);
    }

    private JsonNode get(String path, String token) {
        HttpEntity<Void> request = request(token);
        for (int attempt = 1; ; attempt++) {
            try {
                return restTemplate.exchange(baseUrl + path, HttpMethod.GET, request, JsonNode.class).getBody();
            } catch (HttpStatusCodeException ex) {
                if (ex.getStatusCode().value() == 429 && attempt < MAX_ATTEMPTS && pause(1_500L * attempt)) {
                    continue;
                }
                throw translate(ex);
            } catch (RestClientException ex) {
                log.warn("Trello request failed: {}", ex.getMessage());
                throw new TrelloApiException(HttpStatus.BAD_GATEWAY, "Could not reach Trello. Please try again.", ex);
            }
        }
    }

    /**
     * Trello answers 401 for a bad key, a bad token and a board the user may not see.
     * Only the text of the body tells them apart, and only one of them is fixed by linking again.
     */
    private static TrelloApiException translate(HttpStatusCodeException ex) {
        int status = ex.getStatusCode().value();
        String body = ex.getResponseBodyAsString().toLowerCase();
        log.warn("Trello answered {}: {}", status, body.length() > 200 ? body.substring(0, 200) : body);

        if (status == 401 && body.contains("invalid key")) {
            // Also the answer to an unknown token, or one that was issued for another key.
            return new TrelloApiException(HttpStatus.BAD_GATEWAY, "Trello did not accept the connection. "
                    + "Please re-link your Trello account. If that does not help, TRELLO_KEY on the server "
                    + "differs from the key the web app uses.", ex);
        }
        if (status == 401 && !body.contains("permission")) {
            return new TrelloApiException(HttpStatus.BAD_REQUEST,
                    "Trello access has expired or was revoked. Please re-link your Trello account.", ex);
        }
        if (status == 429) {
            return new TrelloApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Trello is limiting requests. Please try again in a few seconds.", ex);
        }
        if (status < 500) {
            return new TrelloApiException(HttpStatus.NOT_FOUND,
                    "This Trello board does not exist, or your Trello account cannot see it", ex);
        }
        return new TrelloApiException(HttpStatus.BAD_GATEWAY, "Trello is not available right now", ex);
    }

    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
