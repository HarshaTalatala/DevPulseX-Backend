# GitHub Analytics API Testing Guide

## Endpoint Details

**URL:** `GET http://localhost:8080/api/github/insights`

**Authentication:** Required (Bearer JWT Token)

**Description:** Fetches GitHub analytics for the authenticated user including repository count, pull requests, and recent commits (last 7 days).

---

## Request Example

```http
GET http://localhost:8080/api/github/insights HTTP/1.1
Host: localhost:8080
Authorization: Bearer <your-jwt-token>
Accept: application/json
```

---

## Response Example

### Success Response (200 OK)

```json
{
  "username": "johndoe",
  "repoCount": 42,
  "totalPullRequests": 156,
  "recentCommits": 23,
  "fetchedAt": "2025-11-01T18:10:00Z",
  "avatarUrl": "https://avatars.githubusercontent.com/u/123456?v=4",
  "profileUrl": "https://github.com/johndoe",
  "stale": false
}
```

### Error Responses

| Status | Message | When |
| --- | --- | --- |
| 401 | `Please sign in` | The JWT is missing, invalid or expired |
| 400 | `GitHub account not linked` | The user has not linked GitHub |
| 503 | GitHub is unavailable | GitHub failed and there is no earlier result to return |

---

## Testing with cURL

### Windows PowerShell
```powershell
$token = "your-jwt-token-here"
Invoke-RestMethod -Uri "http://localhost:8080/api/github/insights" `
  -Method Get `
  -Headers @{
    "Authorization" = "Bearer $token"
    "Accept" = "application/json"
  }
```

### Linux/Mac (bash)
```bash
curl -X GET "http://localhost:8080/api/github/insights" \
  -H "Authorization: Bearer your-jwt-token-here" \
  -H "Accept: application/json"
```

---

## Frontend Integration

The frontend automatically calls this endpoint when the Dashboard page loads:

```typescript
// Hook: useGithubInsights()
// Location: src/hooks/useGithub.ts
// Used in: src/app/dashboard/page.tsx

const { data: gh } = useGithubInsights();
```

The data is then displayed in:
1. **Stat Cards** - Shows commits (7d) and total PRs
2. **GitHub Analytics Card** - Dedicated section with:
   - Repository count
   - Recent commits (7 days)
   - Total pull requests
   - GitHub avatar
   - Link to GitHub profile

---

## Security Notes

1. **Authentication Required:** All requests must include a valid JWT token from any sign-in method; the account needs GitHub linked
2. **GitHub Token Protected:** The user's GitHub access token is stored encrypted and never exposed in API responses
3. **CORS Enabled:** Frontend origin (http://localhost:3000) is whitelisted in Spring Security configuration
4. **Rate Limiting:** GitHub API has rate limits (5000 requests/hour for authenticated users). The service includes error handling for API failures.

---

## Error Handling

The backend service includes comprehensive error handling:

1. **GitHub API failures:** return the last good result with `"stale": true`, or 503 if there is none. Zeros are never returned in place of an error, and failures are not cached.
2. **GitHub not linked:** 400 with a clear message.
3. **Invalid session:** 401.
