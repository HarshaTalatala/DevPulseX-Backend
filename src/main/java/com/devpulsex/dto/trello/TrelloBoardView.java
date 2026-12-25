package com.devpulsex.dto.trello;

import java.util.List;

public record TrelloBoardView(List<ListView> lists) {
    public record ListView(String listId, String listName, List<CardView> cards) {}

    /** members holds display names, not Trello ids. */
    public record CardView(String id, String name, String desc, List<String> labels, List<String> members) {}
}
