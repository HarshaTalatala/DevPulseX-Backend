# Trello Integration

A user links their own Trello account, a manager connects a board to a project, and a sync copies its cards into tasks. It is read-only: nothing here changes Trello.

## Setup

| Where | Variable | Value |
| --- | --- | --- |
| Backend | `TRELLO_KEY` | API key of the Trello Power-Up |
| Backend | `TRELLO_ENC_SECRET` | At least 32 random bytes; encrypts stored tokens |
| Frontend | `NEXT_PUBLIC_TRELLO_API_KEY` | **The same key** as `TRELLO_KEY`. A token only works with the key it was issued for |

Add the frontend's origin to the allowed origins of the API key on Trello.

## Linking

1. The frontend sends the user to `trello.com/1/authorize` with `scope=read` and a random state.
2. Trello returns the token in the URL fragment, which browsers do not send to servers.
3. The frontend checks the state and posts the token to `POST /api/auth/trello/link`. The backend calls Trello with it and stores it, encrypted, only if Trello accepts it.

A token expires after 30 days; the UI then offers to link again. `POST /api/auth/trello/unlink` revokes the token on Trello and forgets it.

## Endpoints

All under `/api`, all with the Trello token of the signed-in user:

- `GET /trello/boards`: open boards
- `GET /trello/boards/{boardId}`: a board with its lists and cards, read with one Trello request
- `GET /trello/boards/{boardId}/lists`, `GET /trello/lists/{listId}/cards`: raw Trello data
- `GET /dashboard/trello/{projectId}`, `GET /trello/project/{projectId}/sync` (Admin/Manager): the project's board
- `POST /trello/project/{projectId}/sync-tasks` (Admin/Manager): sync, returns `{ created, updated, ignored }`
- `PUT /projects/{id}` with `trelloBoardId` connects a board, `null` disconnects it

## Sync rules

- A task remembers its card's id, so renaming or moving a card updates the task instead of creating another.
- Only what changed on Trello since the last sync is applied. A status or title changed here stays until the same thing changes on the card.
- The list name decides the status: done, complete, finished, shipped or closed; review, testing or QA; doing, in progress or WIP; blocked or on hold; anything else is to do.
- Archiving or deleting a card leaves its task alone. A task deleted here comes back while its card is still on the board.
- Trello returns at most 1,000 cards per board request.

## Errors

| Status | Meaning |
| --- | --- |
| 400 | No account linked, or access expired or was revoked: link again |
| 404 | The board does not exist or this Trello account cannot see it |
| 502 | Trello is unreachable or did not accept the key |
| 503 | Trello's rate limit was still in force after three attempts |
