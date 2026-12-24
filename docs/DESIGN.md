# The look: a road sign

The rider glances at this for half a second, in Shenzhen sun or at night. So the screen is a Chinese road sign:
one flat blue, white numerals, a thin white line inset from the edge. Barlow Semi Condensed (in `res/font`) is drawn
from highway signs and is used for every number and label; Chinese falls back to the system font.

| Token | Day | Night | Use |
|---|---|---|---|
| ground | #0A4DB3 | #050D1C | the whole screen, edge to edge behind the bars |
| panel | #0B57C9 | #0B1A33 | the few places that need a separate surface |
| ink | #FFFFFF | #F2F6FF | numbers, main text |
| ink2 | #C9DCFF | #8FA6CC | labels, secondary text |
| line | #FFFFFF at 85 % | #5E7BB0 | the sign's inset line, bar outlines, 1.5 dp |
| warn | #FFD21F | #FFD21F | battery 20 % and under, climbs in the profile, "needs attention" |
| stop | #FF5A4D | #FF6B5E | only: battery 8 % and under, the battery has cut off |

Follows the system's light/dark setting. Text on `warn`/`stop` fills is #10151F.

Numbers use tabular figures (`fontFeatureSettings = "tnum"`) and never make the layout jump: a value's box is sized
for its widest value. Units sit beside numbers, smaller, ink2, on the baseline. Sentence case everywhere. No emoji,
no cards inside cards, no uppercase tracking, no shadows, no gradients. Corners: the sign's line 22 dp, panels 14 dp,
buttons 14 dp. Touch targets at least 56 dp while riding (gloves).

## Scooter or bicycle

At every launch two signs fill the screen, one drawing and one word each (`VehicleScreen`). Not during a ride. The main
screen begins with the vehicle's name and a switch of the two drawings, like the one for people. A bicycle has everything
but electricity: no battery, people, power, Wh or range. Its sign shows all kilometres ridden, its riding sign only the speed,
its floating window distance and time. Its roads are colored by slope (`ColorScale.SLOPE`, percent: light blue −10, green −3, white 0,
yellow 3, orange 10, red 15 and more). The data of the two is kept in separate files and never mixed.

## Main screen, not riding

Top to bottom, one scrollable column, 20 dp sides:
1. The sign (about 45 % of the height): real battery percentage huge (about 120 sp, bold) with "%", and next to or
   under it the range "52 km left"; the battery bar (outlined, filled from the left, soft lighter zone showing the
   uncertainty); a quiet line "ANT app shows 71 %". While the capacity is not yet learned: "about" before the range.
2. "Who is riding?" two large equal buttons with one figure or two figures drawn (own vector), "1 person" /
   "2 people", each with its own range underneath. The last choice stays selected.
3. A full-width white button "Start ride" (text in ground blue).
4. Where you parked: when and how far away, a still map (220 dp, 14 dp corners, the sign's line around it) with the
   last ride and a "P" sign at its end, and "Directions". Only once there is a parking spot. Tapping opens the map.
5. Your battery: real capacity "31.4 Ah" against "45 Ah on the label", a "still learning" hint that says what helps
   ("Ride from nearly full to under a third once, and this becomes exact") until learned >= 0.8, full-charge range,
   weakest cell, temperature. Tapping opens the battery page with every cell as a small bar.
6. Rides: list, newest first: date, people, km, Wh/km, climb; tapping opens the ride.

A row "Updates" stands under the sign while there is a new version, and always at the very end.

## The map

In the sign's own colours, day and night: flat blue land, darker water, light streets, white names. Nothing else is
drawn on it but the ride (in the colors of the scale, like its profile), a ring where it began, the "P" and a green dot for the
rider. The words about the map data stay on it: its licence asks for them.

## Riding

The battery's and its lowest cell's voltage stand small at the right of "km/h". Screen stays on. Speed huge (about 190 sp) in the middle of the sign, "km/h". Under it battery % and range side by
side at about 56 sp with the battery bar. Then the ride strip: the altitude profile of the ride as a filled
silhouette, coloured by the battery's power on a scale that is the same for every ride (`ColorScale.POWER`, in kW: light blue −1.6, green −0.4, white 0, yellow 1, orange 2, red 4 and more; its legend is always near), bars under the road for how strongly braking charged, with the climbed metres; then a row: Wh/km
now, ride average, power kW, distance, time. A small 1/2 people switch, a "Float" button and "End ride" (asks once
with the same button turning into "End ride?" for 3 s, no dialog). In landscape the sign goes left, the rest right.

## Floating window (picture-in-picture, 16:9)

Only: speed (left, largest), battery % and range (right), a thin battery bar along the bottom, the sign's line around
it. Text sized from the window's own size. No buttons. Leaving the app during a ride, or while the battery is
connected, floats it by itself; the "Float" button does it on demand.

## States that must be handled in words

First run (what the app needs and why, one permission step at a time, asked at the moment it is needed), Bluetooth
off, looking for the battery ("Close the ANT app: the battery only talks to one app at a time"), needs password, GPS
off / looking for satellites (speed shows "–"), battery cut off, connection lost during a ride (values dim, last seen).
