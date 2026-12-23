---
title: StayDesk — 3.0.0 Beta Smoke Checklist
last_updated: 2026-12-23
pdf_options:
  format: Letter
  margin: 1.25in 1in 1in 1in
stylesheet: ../style/staydesk.css
---

# 3.0.0 Beta Smoke Checklist

Walk through this on **beta** before 3.0.0 goes to production. It covers everything the rebuild changed at the front desk. Beta has its own database, separate from production, so nothing you do here touches real guests, stays or payments. Work top to bottom: later sections reuse the guests made in earlier ones.

Write down anything that looks wrong, even if it's small: what you did, what you expected, and what happened instead.

---

## Before you start

- [ ] Put **TEST** in each guest's last name so your guests are easy to find among anything else on beta.
- [ ] Confirm beta is taking payments in test mode before running a card. Never use a real card on beta.
- [ ] When the card form asks for a card, use the Authorize.net test card:
  - **Card number:** 4111 1111 1111 1111
  - **Expiration:** any future date, such as 12/30
  - **CVC:** any 3 digits, such as 123
  - **ZIP:** any 5 digits, such as 12345. ZIP **46282** makes the card decline, to see how a declined card looks.
- [ ] Have two people available, or two logins: a **front desk** login and a **manager** login (for approvals).
- [ ] Expect no door codes anywhere on beta. No locks are linked to it, so door codes can only be checked in production, and only after the new locks have been installed.
- [ ] Note today's date. Several steps use "tonight," "in 3 days," and so on.

---

<div style="page-break-inside: avoid; break-inside: avoid;">

## 1. Signing in and PIN lockout

- [ ] Sign in with a front desk username and PIN. The dashboard loads.
- [ ] Sign out. Using a **spare test employee** (not your own login), enter the wrong PIN 5 times.
- [ ] The 6th try, even with the **right** PIN, is refused with the same message as a wrong PIN.
- [ ] 15 minutes later, the right PIN works again.

*Don't do this with a real employee's login. They'd be locked out for 15 minutes.*

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 2. Features that should stay hidden

- [ ] **Inventory** doesn't appear in the sidebar.
- [ ] Going to `/book` and `/inventory` directly shows a not-found page, not the feature.
- [ ] The public welcome page is the classic one the motel has always had.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 3. A walk-in for tonight

- [ ] Click **New Reservation**. The guest picker opens on the **guest list**, not on a choice between new and returning.
- [ ] Search for a returning guest and select them. **Continue** moves on.
- [ ] Go back and use **New Guest** to add *Walk TEST*. **Back** returns to the list.
- [ ] Book *Walk TEST* for tonight → tomorrow. Open **How this is priced** and check the nightly math is right.
- [ ] Take payment as the desk normally would. The reservation shows **Confirmed**.
- [ ] Click **Check In**, pick a room, and finish. The card shows **Checked In** and the room number.
- [ ] Click **Door Code**. It says **No active door code found for this reservation.** That's expected: no locks are linked to beta.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 4. Moving a checked-in guest

- [ ] On *Walk TEST*, click **Move Room** and pick another free room. The card shows the new room.
- [ ] Try moving them to a room marked for maintenance. It's refused, saying the room is marked for maintenance.
- [ ] Try moving them to a room someone else is in tonight. It's refused, naming the room and dates.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 5. A phone booking for later

- [ ] Book *Phone TEST* from 3 days out to 5 days out. Choose **Pay Later (at Check-In)**. It shows **Confirmed**.
- [ ] It shows a **Collect Payment** button but no **Payment needed** badge, since it's paying at check-in.
- [ ] If it was booked by room type, use **Assign Room** to give it a room. Then assign a room of a **different** type and confirm the card now shows that type.
- [ ] **Edit**: add one night and one adult, then **Save**. The new dates and price show. No manager was asked for (nothing's been paid yet).
- [ ] **Cancel** → **Yes, Cancel**. The card shows **Cancelled**.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 6. Changing a paid stay (manager approval)

Use *Walk TEST*, who has paid.

- [ ] **Extend Stay** by 2 nights and pay for the extra nights. **Stay Extended** confirms the new checkout date.
- [ ] **Edit** and move the checkout date one night **earlier**, then **Save**. **Manager Approval** pops up.
- [ ] Have the manager **Cancel** the approval. Nothing changes: same dates, same price.
- [ ] Do it again and have the manager approve with their PIN. The stay is one night shorter and the removed night is refunded.
- [ ] Try moving a checked-in guest's checkout to **before today**. It's refused, telling you to check them out instead.
- [ ] Try changing a paid stay's **check-in** date to shorten it. It's refused, telling you to move the checkout date instead.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 7. Checkout and the folio

- [ ] **Check Out** *Walk TEST*. The folio opens straight away.
- [ ] The room charge and the extension each appear **once**. Nothing is charged twice.
- [ ] The total matches what the guest paid. Nothing shows as owing.
- [ ] On a checked-in TEST guest, click **Edit** → **Add Extras**, pick one from **Select an extra...** and click **Add**. It says **Added.** and the extra shows on the folio at checkout.
- [ ] Check in a guest for 3 nights, then check them out after 1. The checkout date changes to today and the unused nights show as **non-refundable unused nights**.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 8. Paper stays (guests from the paper days)

Go to **Enter a Paper Stay** (`/paper-stay`). Enter three guests who "checked in on paper" 3 days ago and leave in 2 days.

- [ ] **Paper TEST One**, **Paid in full**. Leave the price blank so the system price is used. The card shows **Checked In** in the right room, with nothing owing.
- [ ] **Paper TEST Two**, price charged on paper **$250**, **Paid part of it**, **$100** paid. The page says **$150.00 will show as owing** before you save.
- [ ] **Paper TEST Three**, **Not paid yet**. The full price shows as owing.
- [ ] Each stay's folio shows a **paper price adjustment** line when the paper price differed from the system price.
- [ ] Try entering a paper stay in a room that's already taken for those dates. It's refused.
- [ ] **Paper TEST One** has no **Payment needed** badge and no **Collect Payment** button. **Paper TEST Two** and **Three** show both.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 9. Collecting what a guest owes

Use the paper stays from section 8.

- [ ] On **Paper TEST Two**, click **Collect Payment**. It shows a stay total of $250.00, $100.00 paid so far, and **$150.00 owed**. The amount starts at $150.00.
- [ ] Change the amount to **$500** and pick any way to pay. It's refused: **That's more than the $150.00 owed.**
- [ ] Change the amount to **$50**, choose **Paid Outside the System**, then **Record $50.00 Paid**. It says **$100.00 is still owed.** The badge is still there.
- [ ] **Collect Payment** again. Choose **Card** and pay the remaining $100.00 with the test card. It says **Nothing more is owed on this stay.** The badge and the button are gone.
- [ ] On **Paper TEST Three**, **Collect Payment** doesn't offer **Card on File** (there isn't one). Pay the full amount with **Paid Outside the System**. The badge and the button are gone.
- [ ] Check in another TEST guest with the test card, then add an extra (**Edit** → **Add Extras**). The guest now shows **Payment needed**. **Collect Payment** offers **Card on File**; charge the extra to it and the badge goes away.

*Paid Outside the System is for cash, or a card run on the standalone terminal. Nothing is charged; the app just records it.*

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>
<div style="page-break-inside: avoid; break-inside: avoid;">

## 10. History

- [ ] Open **History** on *Walk TEST*. It lists, in order: booked, checked in, moved rooms, stay extended, edited (with **approved by** and the manager's name), checked out.
- [ ] Each entry shows **who** did it. Steps done while signed in show that person's name, not "Not signed in."
- [ ] **History** on a paper stay shows **Entered from paper**, then each payment from section 9: **Charged** with the amount, and how it was paid (for example *paid outside the system*).
- [ ] **History** on *Phone TEST* shows booked, edited, room assigned, and cancelled.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 11. Reports

- [ ] Run each report for a range that **ends today**. Today's activity is included: the end date counts.
- [ ] By-room numbers match the nights actually stayed. A 2-night stay counts as 2 nights, not more.
- [ ] Revenue for the range matches the TEST payments you made, including the ones paid outside the system.

<div style="page-break-inside: avoid; margin-bottom: 24px;">
<p><strong>Notes:</strong></p>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
<div style="border-bottom: 1px solid #94a3b8; height: 30px;"></div>
</div>

</div>

<div style="page-break-inside: avoid; break-inside: avoid;">

## 12. Wrap up

- [ ] Optional: check out any TEST guests still checked in, so the rooms are free for the next round of testing.
- [ ] Tell Ryan everything you wrote down, including anything that worked but felt confusing.

**Tested by:** ____________________________  **Date:** ____________  **Beta version:** ____________

</div>

---

<div style="page-break-before: always;"></div>

## Problems found

Write down anything that went wrong or felt confusing, one per row. Use the back of the page if you run out of room.

<table>
<thead><tr><th style="width: 12%;">Section</th><th style="width: 29%;">What I did</th><th style="width: 29%;">What I expected</th><th style="width: 30%;">What happened</th></tr></thead>
<tbody>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
<tr><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td><td style="height: 0.6in; border: 1px solid #cbd5e1; background: #ffffff;"></td></tr>
</tbody>
</table>
