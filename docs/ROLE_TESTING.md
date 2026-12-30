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

### Check class and examination bookings

1. As **faculty-01**, choose **Book a room or lab → CSE Exam Room 101 → Request this resource**. Select **Examination** under **Booking type**, then enter the course and expected attendance. For the default 60-seat room, try 61 to see the capacity warning. Reduce attendance to 55.
2. Choose your class under **Class section** if the department has sections. The label includes the programme, branch, batch, section and current semester. Students can select their own enrolled section. Department staff can select sections for that department. A section is optional for groups spanning classes.
3. Choose a future time. An overlapping confirmed booking or closure blocks the form. If available, select another venue on the same campus to keep your time and check the new review order. A pending request does not reserve the slot.
4. As **hod-cse**, open **Review requests**. Check the course, section, headcount and current capacity. Return the request for clarification and resubmit it as faculty. Confirm the details are preserved. To change rooms or dates, cancel and submit a new request.
5. As **club-organizer**, choose **Event or workshop** for the auditorium. Enter expected attendance. No course is required. General requests and equipment bookings still use the original form.

### Import new members

1. As **local-admin** choose **Administration → Bulk import → Download CSV template**. Use test identities outside the existing membership list. An existing college member cannot be upgraded through an import.
2. Fill the template with the official college email and a unique roll number or employee ID. Choose STUDENT, FACULTY or HOD. Copy the campus and department names from Organization. Students also need an existing programme, branch, batch and section. Use CSV UTF-8 when exporting from Excel.
3. Duplicate a row and check that preview prevents confirmation. Correct it and upload again. Confirm HOD access separately where applicable. Verify the history shows pending records.
4. Sign in with the new member’s verified Keycloak account. Check the college ID in Profile & settings, then refresh import history as the administrator. No activation mail is sent. Cancel an unused invitation to release its ID and email.

### Record attendance from a class

1. Enrol a student and allocate a subject as described below. As **hod-cse**, open **Timetable → Schedule class**. Select the allocated subject, a room and a future time. Verify the correct section and instructor. Use a class or practical.
2. Once class starts, as **faculty-01** open **Timetable → Take attendance**. Search by name or ID. Mark everyone present and change an individual to absent. Save a draft.
3. As **student-01**, verify the draft has no effect on **Overview → My attendance**. Resume the draft as faculty and submit. Refresh the student dashboard. Check subject and overall counts.
4. Within 24 hours use **View attendance → Save corrections**. Verify the percentage changes without increasing the conducted count.

### Edit a personal profile

1. As **student-01**, select your name at the bottom of the sidebar and open **Profile & settings → Edit profile**. On a phone, open the navigation menu first.
2. Enter a preferred name, contact email, phone and interests. Use sample details. Save and refresh. The college record and registered name should stay unchanged. Clear a field and save again to remove it.
3. As **faculty-01**, enter an office location and consultation hours. Leave sharing off and save. A student enrolled in your subject should see no office details in **Subjects**.
4. Turn on sharing and refresh the enrolled student's **Subjects** page. Verify that only the office and hours appear. Turn sharing off again and refresh to verify removal.
5. Open the profile in two tabs. Save a change in the first, then try saving older details in the second. The second save should report a conflict. Cancel and reopen the editor to load the latest details.

### Allocate a subject without an administrator

Use a CSE section that already has a student enrolled. For initial section placement, use **Administration → Academics → Student enrolment**. This is a one-time setup for the section.

1. As **hod-cse**, open **Subjects → Allocate subject**. Enter CS301 and Database Systems. Select your CSE section and the instructor for **faculty-01**.
2. As **faculty-01**, open **Subjects → Class list** and search for your student. The faculty account can view this list without asking an administrator.
3. As **student-01**, open **Subjects**. Verify the subject code, semester and instructor. Class lists and allocation controls should be absent.
4. As **hod-cse**, use **Change faculty** if you have another eligible instructor. Refresh the first instructor's Subjects page to verify the subject has disappeared. Use **Archive** to remove the test offering. Neither operation modifies the timetable.

### Check a weekly timetable

1. As **local-admin**, open **Administration → Academics → Student enrolment**. Assign **student-01** to a section in CSE, for example batch 2024–2028, semester 6, section D. Verify the department has an assigned classroom and an active faculty member.
2. As **hod-cse**, open **Timetable → Schedule class**. Choose your section, **faculty-01** and an available room. Enter Database Systems, a future date and times in campus local time. Set three weeks, expand **Skip dates for holidays or breaks**, skip the second date and publish two sessions.
3. As **student-01** and **faculty-01**, open **Timetable** and use the date picker to visit the first week. Verify the room and instructor. The second week should omit this class. Neither user should have scheduling controls unless they also hold a scheduling role.
4. As **hod-cse**, try an overlapping class in another room with the same instructor or section. Verify that the whole series is rejected. Open **Resource calendar** to check the hold on the original room.
5. On the first session choose **Cancel class → This and all later sessions in this series → Confirm cancellation**. Check that both future holds disappear. Refresh the student timetable to verify the cancellation.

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
- **campus-admin** opens **Academic setup** to manage programmes and student enrolments within the assigned campus. Use **Assign roles** to inspect delegated options. Institution-wide settings and senior grants are restricted.
- **local-admin** opens **Academic setup** and selects a department. Check the existing programme, branch, batch and section before creating more. Use **Student enrolment** for enrolment and **Department settings** for the designated HOD. **Design approvals** opens the workflow designer. Use **Booking policies** to inspect existing routes. See the [academic setup guide](../README.md#configure-your-own-college) before changing shared policies.
- **local-probe** is a multi-role test account. Check ordinary member actions, institution switching where available, and the absence of administrator controls. The shortcuts combine responsibilities across active grants.

## Finish the exercise

Cancel any future test reservations from the requester's **My requests** if they are no longer needed. Close test tickets through dispatch. Audit history remains available. Do not remove the database volume to clear examples.
