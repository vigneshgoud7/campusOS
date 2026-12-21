# CampusOS · Phase 1 design review

A student should be able to see who owns the next decision on a lab request. A technician should be able to take the lab out of service. A university should be able to explain how both decisions affected the calendar. These are the three operations around which this design is organized.

| Review question | Design document |
|---|---|
| Who can do what, and how will we know it works? | [Product requirements and SRS](REQUIREMENTS.md) |
| Which components must succeed together? | [System architecture and module interactions](SYSTEM_DESIGN.md) |
| What happens on a race, retry, or denied request? | [Application contracts and sequences](LOW_LEVEL_DESIGN.md) |
| Which relationships does PostgreSQL enforce? | [Physical schema and ER diagrams](DATA_MODEL.md) |
| What changes with the unread notification index? | [Database verification and query plans](DATABASE_VERIFICATION.md) |
| Which dependencies earn their cost? | [Technology choices and compatibility](TECHNOLOGY.md) |
| Where does the code go, and what proves each phase works? | [Repository and implementation roadmap](ROADMAP.md) |
| What is complete and what needs review? | [Project status](../PROJECT_STATUS.md) |

**Design baseline.** The source of product policy is the [CampusOS blueprint, v1.0](../CampusOS_Complete_Project_Blueprint.docx). Its chapters 1–7 define users and scope, 8–10 the business engines, 11–20 the architecture and operations, and 21–24 the acceptance criteria and references. The accompanying build brief supplies the 17 delivery phases, the separate Authorization module and the final demonstration. Phase 1 was approved. Consult [project status](../PROJECT_STATUS.md) for implementation evidence and the active review checkpoint.
