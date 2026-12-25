package com.devpulsex.dto.trello;

/** ignored counts the cards that had not changed since the last sync. */
public record TrelloSyncResult(int created, int updated, int ignored) {}
