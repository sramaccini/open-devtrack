# Dashboards and reports

## Your dashboard

![Your dashboard](images/dashboard.png)

Home › Dashboard is the first screen after signing in. It counts, across your projects:

| Indicator | What |
| --- | --- |
| Assigned to me | Your open issues |
| Overdue | Your open issues past their due date |
| In review by me | Issues in progress whose reviewer you are |
| Reported by me | Open issues you reported |
| Critical bugs | Open bugs with the highest priority in your projects |
| Resolved this week | Issues of your projects resolved since Monday |

Below them:

- **My open issues**: your open issues, which you can sort and filter. A key opens the issue.
- **My filters**: your saved filters marked «On my dashboard» in the search, with the number of issues each one finds
  now ([Search and ODQL](search.md#saved-filters)).

An [archived](issues.md#archive) issue counts in none of these numbers, is not among your open issues, and is not
counted by a filter unless its query names `archived`.

## The dashboard of a project

![The dashboard of a project](images/project-dashboard.png)

«Dashboard», on the screen of a project, opens its reports. Every member of the project sees them.

| Report | What |
| --- | --- |
| Open, In progress | The issues of the project not done, and those in a status of the category In progress |
| Resolved | The issues resolved in the last 30 days |
| Cycle time | The median number of days from start to done, of the issues resolved in the last 30 days that went through a status in progress |
| Burndown | The story points left in a sprint, day by day, against the ideal line. «Sprint» picks one, and empty means the active sprint, or else the last one |
| Velocity | The points committed at the start and the points done, for the last six completed sprints |
| Cumulative flow | The issues per status category, day by day, for the last 30 days |
| Created vs resolved | The issues created and resolved each day, for the last 30 days |
| Time tracking | The issues of a sprint with their original estimate, the time logged on them in all and during the sprint, and the remaining estimate, in hours, with the totals. «Sprint» picks one, as for the burndown. The issue furthest beyond its estimate comes first, and an issue whose logged and remaining time exceed its original estimate is highlighted |
| Logged time | The hours each person logged on the issues of the project, week by week (from Monday), for the last 8 weeks, grouped by person with the total of each. Grouped by week instead, it gives the total of each week |

What there is now leaves [archived issues](issues.md#archive) out: Open and In progress. What happened keeps them:
Resolved, Cycle time, Burndown, Velocity, Created vs resolved, Time tracking and Logged time. The Cumulative flow has
them on the days before the archive, not on the days after.

The days are counted in the time zone of the installation. The reports are updated a moment after each change, and
once every night for the days with no change. They count only the issues you see: those of a security level you are
not in are left out ([Issues](issues.md)). In the burndown, velocity and cumulative flow, an issue you see only as
its reporter or assignee is left out too. The time reports count the work logged on the issues you see, those of
their level too; a work log counts on the day it started. An issue moved to another project takes its time with it, also
out of the sprints it was in.
