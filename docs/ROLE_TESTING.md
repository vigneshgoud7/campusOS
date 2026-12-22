# Try CampusOS with the demo roles

Open [CampusOS](http://127.0.0.1:18080) and choose **Alder Institute**. Use a separate browser profile for each user or sign out between accounts. Ordinary tabs share a session. For a new checkout, follow the [local setup](../README.md) first.

Passwords are in the local ignored `.env`. For a demo login, uppercase the username and replace hyphens with underscores. For example, `faculty-01` uses `CAMPUSOS_DEMO_FACULTY_01_PASSWORD`. The original accounts use `CAMPUSOS_ADMIN_PASSWORD` and `CAMPUSOS_SMOKE_PASSWORD`. Generate a fresh code for the administrator you are signing in as.

| Administrator | PowerShell command from the repository root |
|---|---|
| local-admin | `.\infrastructure\admin-code.ps1` |
| campus-admin | `.\infrastructure\admin-code.ps1 -User campus-admin` |

Use a different title and future time for each booking. The examples assume the original demo policies. If an administrator changed them, use the review order displayed on the form. Refresh an already open inbox after another person acts.

## 1. Try the student and faculty routes

1. **student-01** opens **Find a resource → Robotics Lab → Request this resource**. Enter a title such as Robotics practice, a free hour tomorrow and the purpose. Verify that the form shows Faculty review followed by HOD review. Submit. Open **Track my requests** and filter by **In review**.
2. **student-02** searches **My requests** for the same title. The first student's private request should be absent. Both students can see confirmed availability on the calendar.
3. **faculty-01** opens **Review requests**, searches for the title and checks the requester and time. Select **Approve → Record decision**. The student should still see **In review**.
4. **hod-cse** opens **Review requests** and approves. The student should see **Confirmed** if the slot is still free. Check both reviewers in the timeline. A conflict means the slot was not allocated.
5. **faculty-01** opens **Book a room or lab → CSE Exam Room 101 → Request this resource**. Try a different slot. The route should show HOD review only. Confirm that **hod-cse** receives it directly.
6. For a second attempt, choose **Return for clarification** with a reason. The requester can filter by **Returned**, open the item, select **Provide clarification** and resubmit. Rejection ends the review instead.

## 2. Try shared venues and administrator review

| Sign in as | Action | Expected result |
|---|---|---|
| club-organizer | **Request an event venue**, choose Alder Auditorium and enter the event time and purpose | Campus review |
| hod-cse | **New request**, select Computer Lab | Campus review, no self-approval |
| campus-admin | **Review requests**, search for either title and approve or reject with a reason | Requester sees the decision |
| campus-admin | Submit a new booking for Computer Lab | Institution review by local-admin |
| local-admin | Open **Approval inbox** and inspect the administrator's booking | Decide independently |

## 3. Check resource permissions

**resource-manager** opens **Manage inventory**. The scope should read **Resources I manage**. Open Computer Lab and confirm **Edit resource** is available. Cancel the edit. Switch to **All visible resources** and open Electronics Lab. The CSE manager cannot edit that ECE lab. This department-scoped manager cannot create campus-wide inventory.

## 4. Hand off a repair

1. **student-02** opens **Report an issue**. Choose Alder North, give a location such as North foyer, enter a unique issue title and description, then submit.
2. **dispatcher-01** opens **Triage and assign**. Open that ticket, choose **Triage and set deadline**, enter a future SLA deadline and apply the change. Leave resource blocking off for this exercise.
3. In the same ticket choose **Assign technician**, select **Ishan Patel** and apply. The ticket leaves the dispatch queue. **All visible tickets** includes work already assigned.
4. **technician-01** opens **My assigned repairs**, picks the ticket and clicks **Start repair**. Enter the work performed in Notes and click **Mark resolved**.
5. **dispatcher-01** refreshes **Triage and assign**, verifies the resolution and chooses **Close ticket** or **Reopen ticket**. The student checks **Maintenance → Reported by me**.
6. **Check overdue work** shows unresolved tickets past their deadlines. An empty list is normal for a new installation.

## 5. Inspect activity and configure the college

- **auditor-01** opens **Inspect events**, filters by actor and record type and opens a matching event. Use **View activity** to switch the reporting period. Only events in the authorized scope are visible. The auditor has no Administration screen.
- **campus-admin** opens **Academic setup** to manage programmes and student assignments within the assigned campus. Use **Assign roles** to inspect delegated options. Institution-wide settings and senior grants are restricted.
- **local-admin** opens **Academic setup** and selects a department. Check the existing programme, branch, batch and section before creating more. Use **Student assignments** for enrolment and **Department settings** for the designated HOD. **Design approvals** opens the workflow designer. Use **Booking policies** to inspect existing routes. See the [academic setup guide](../README.md#configure-your-own-college) before changing shared policies.
- **local-probe** is a multi-role test account. Check ordinary member actions, institution switching where available, and the absence of administrator controls. The shortcuts combine responsibilities across active grants.

## Finish the exercise

Cancel any future test reservations from the requester's **My requests** if they are no longer needed. Close test tickets through dispatch. Audit history remains available. Do not remove the database volume to clear examples.
