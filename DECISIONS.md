# DirectVC Architectural & Design Decisions

This document records technical and design decisions made during the implementation of DirectVC in accordance with `DESIGN.md` and the Agent Rules in `CHECKLIST.md`.

---

## Decision Log

### 1. Repository and Workspace Structure
* **Decision:** Android project placed in `app/`, Go signaling daemon placed in `server/`.
* **Rationale:** Clean separation of the mobile client and the laptop signaling daemon as specified in `DESIGN.md` Section 7.3 and `CHECKLIST.md` Phase 0.
