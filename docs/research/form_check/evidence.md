# Form check: the evidence behind the scores

Compiled 2026-12-08. The machine-readable version is `evidence.json` in this folder. Every number has a citation. Numbers marked **unverified** have no peer-reviewed source and must be presented in the app as heuristics.

## TL;DR for the scoring engine

- Bar velocity and velocity loss **describe** a set. They are not a form grade.
- Minimum velocity thresholds (MVT) vary a lot between people and from day to day for the same person. Show "near your limit" as a range. Never give a precise RIR or 1RM from one video.
- Video velocity is less accurate than a linear transducer. The 0.1 m/s errors measured for Metric VBT are about the size of the gap between a max grind and a hard rep.
- Video bar position error is about ±5 cm. A "drifts under 5 cm" check is inside the noise.
- No validated cm or degree thresholds exist for bar drift, torso-angle change or descent time. Score these only as **rep-to-rep consistency**, with small weights, and label them as heuristics.
- Depth: pose landmarks are joint centres, not the hip crease or the top of the knee. MediaPipe under-read squat knee flexion by ~14° in one study. Use a "borderline" zone of ±5–8°.

## 1. Velocity at 1RM (MVT)

| Lift | Population | V1RM (m/s) | Source |
|---|---|---|---|
| Full squat (Smith) | 80 strength-trained men | 0.32 ± 0.03 (range 0.24–0.37) | Sánchez-Medina 2017, doi:10.1055/s-0043-102933 |
| Back squat (free) | 17 strength-trained men | 0.24 ± 0.06; between-day ICC 0.42, CV 22.5 % | Banyard 2017, doi:10.1519/JSC.0000000000001657 |
| Back squat | powerlifters | 0.23 ± 0.05 | Helms 2017, doi:10.1519/JSC.0000000000001517 |
| Bench press | 120 young men / 75 athletes | 0.16 ± 0.04 / 0.17 ± 0.04 | González-Badillo & Sánchez-Medina 2010, doi:10.1055/s-0030-1248333; Weakley 2021 Table 2, doi:10.1519/SSC.0000000000000560 |
| Bench press | powerlifters | 0.10 ± 0.04 | Helms 2017 |
| Deadlift | powerlifters / active men | 0.14 ± 0.05 / 0.16 ± 0.05 (Ruf: 0.15) | Helms 2017; Lake 2017, doi:10.3390/sports5030070; Weakley 2021 Table 2 |

Squat load equation (Smith full squat, MV): %1RM = −12.87·MV² − 46.31·MV + 116.3 (R² 0.948, SEE 4.3 %1RM). For reference, MV is ~1.19 m/s at 40 % and ~0.67 m/s at 80 % (Sánchez-Medina 2017).

No study found separates sumo from conventional deadlift velocity at 1RM.

### How reliable are 1RM and RIR estimates from velocity? Not very, for an individual on free weights.

- **Squat 1RM prediction:** the best method had an SEE of 10.6 kg (CV 7.4 %). Individual errors ran from −5.5 % to +27.8 %, and every method differed significantly from the actual 1RM (Banyard 2017).
- **Deadlift 1RM prediction:** predictions were 16–28 kg below the actual 1RM (9–15 %). The authors conclude that individual load-velocity profiles "should not be used" to predict deadlift 1RM (Lake 2017, n = 12).
- **Weakley 2021:** the review says the MV–%1RM relationship is subject-specific and depends on the exercise, technique, sex and device. It expects prediction accuracy to be "compromised during free-weight lower-body exercises".
- **Training status:** experienced squatters were *slower* at 1RM than novices. The RPE–velocity correlation was r = −0.88 for experienced and −0.77 for novice squatters (Zourdos 2016, doi:10.1519/JSC.0000000000001049).
- **Within-person consistency:** the velocity at which a set stops with 2, 4, 6 or 8 RIR is consistent within a person (CV 4.4–8 %) across loads (Morán-Navarro 2019, doi:10.1519/JSC.0000000000002017). This supports **personal** calibration, not population cut-offs.

## 2. Velocity loss and proximity to failure

- **Fatigue marker:** velocity loss correlates with peak lactate (r = 0.93–0.97) and with other fatigue measures (r = 0.91–0.97). Bench loses more velocity than squat (Sánchez-Medina & González-Badillo 2011, doi:10.1249/MSS.0b013e318213f880).
- **Velocity loss vs % of possible reps done:** R² 0.97 (bench) and 0.93 (squat). At the same velocity loss, bench lifters had done a smaller share of their possible reps than squatters. Reps-to-failure varied between people (CV 15–22 % bench, 26–34 % squat) (Rodríguez-Rosell 2020, doi:10.1519/JSC.0000000000002881).
- **Squat rules of thumb (secondary, weak):** 20 % velocity loss is about half the possible reps, and 40–50 % is at or near failure (Pareja-Blanco 2019, doi:10.3390/sports7030059). For bench, 30 % is about half the possible reps (González-Badillo 2017, doi:10.1055/s-0042-120324, cited secondarily).
- **Counter-evidence (Jukic 2023, doi:10.1007/s00421-023-05155-x):** in free-weight back squats, the % of reps completed at a given velocity loss did not agree across two sessions. Prediction errors exceeded 10 %, with both general and individual equations.
- **Prescription ranges:** under 20 % velocity loss means low fatigue; 20–40 % is used for hypertrophy and conditioning phases; 10/20/30 % are the commonly studied steps (Weakley 2021).

## 3. Technique criteria

| Check | Evidence | Status |
|---|---|---|
| Squat depth, IPF | Top surface of the legs at the hip joint lower than the top of the knees (IPF Technical Rules, 2026 book) | rule (wording via secondary sources) |
| "Parallel" | Anterior thigh parallel to the floor. Literature has no unanimous definition. Full squat = top of thighs below horizontal, knee ~35–45° (Rojas-Jaramillo 2024, doi:10.3389/fspor.2024.1477796; Sánchez-Medina 2017) | moderate |
| Bottom position, powerlifters | Hip 51–56°, knee 51–57°; the hip is less flexed as the load rises (Giustino 2024, doi:10.3389/fspor.2024.1454309, n = 17, 2D video) | weak, descriptive |
| Descent tempo | Lab protocols control the eccentric at ~0.50–0.70 m/s for standardization (Sánchez-Medina 2017). No norm says a given descent time is "good". | **unverified** as a scoring threshold |
| Sticking region | From the first peak bar velocity to the first local minimum in the ascent, in near-max lifts (Larsen 2021, doi:10.3389/fspor.2021.691459; Elliott 1989 PMID 2779404) | moderate. Label it; don't penalize it |
| Sumo vs conventional | Sumo trunk 5–10° more upright; conventional bar travel, work and energy 25–40 % greater (Escamilla 2000, doi:10.1097/00005768-200007000-00013) | moderate |
| Bar drift (squat, deadlift) | No cm threshold found | **unverified** |
| Bench bar path | Experienced pressers move the bar up and back toward the shoulders (a J-path). Only a practitioner source (strongerbyscience.com) was found. | **unverified**; never penalize |
| Back / torso angle hold | No threshold found | **unverified**; compare within the set only |

## 4. Measurement validity

**Velocity apps vs reference devices**

| Tool | Result | Source |
|---|---|---|
| RepOne LPT vs Vicon | RMSE 0.01–0.04 m/s | Renner 2024, doi:10.1371/journal.pone.0313919 |
| Qwik VBT | RMSE 0.01–0.04 m/s, no missed reps | Renner 2024 |
| Metric VBT, MyLift | RMSE 0.04–0.14 m/s. Metric missed 52 reps (33 deadlift) and logged 16 ghost reps; MyLift missed 175 (168 bench) | Renner 2024 |
| Metric VBT vs Vicon (60 fps, 1.5 m) | Velocity bias +0.06 to +0.13 m/s; ROM error −5.5 to +4.9 cm (squat), −5.8 to +3.6 cm (bench). Authors: "currently insufficient for guiding VBT" | Trowell 2024, doi:10.7717/peerj.17789 |
| Metric VBT vs GymAware | Squat CCC 0.98–0.99; bench and deadlift 0.87–0.95; displacement CCC < 0.77; detected 94.3 % of reps | Puppyn 2025, doi:10.1177/17479541251391967 |
| PowerLift / MyLift (240 fps, frames marked by hand, measured ROM) | Squat r 0.986, SEE 0.04 m/s; bench r 0.973, SEE 0.05 m/s. The developer was first author. | Balsalobre-Fernández 2017, doi:10.3389/fphys.2017.00649 |
| WL Analysis | Met validity but not reliability criteria (review; primary study not found) | Puppyn & Brughelli review (AUT repository), weak |
| Devices overall | Most of the 44 studies reviewed lacked a gold-standard criterion | Weakley 2021, doi:10.1007/s40279-020-01382-w |

**Pose estimation**

| Model / setting | Error | Source |
|---|---|---|
| OpenPose, sagittal 2D, walking | MAE: hip 4.0°, knee 5.6°, ankle 7.4° (best case) | Stenum 2021, PMC8099131 |
| OpenPose, 45° oblique views, lunges | RMSE: knee 15.5–29.4°, hip 15.2–25.3° | Baldinger 2025, doi:10.3390/s25030799 |
| BlazePose Heavy, squats | RMSE 8.8°, rising to 25.4° under the stress test; static 15.5° | Yue 2026 JMIR preprint 102399 (snippet only) |
| MediaPipe, squats | Knee flexion under-read by −13.9 ± 15.1° | Cosoli 2026 (snippet only) |
| ML Kit Pose | 33 landmarks, ~30 fps (base model, Pixel 4). Beta API; face and full body must be visible; z is not true 3D | developers.google.com/ml-kit/vision/pose-detection |

## 5. Scoring guidance and caveats

See `scoringGuidance` and `caveats` in `evidence.json`. In short:

- Every check reports pass, borderline or not measured, together with the measured value and its error band.
- A failed quality gate shows "not enough to score".
- MVT is personalized from the user's logged failures and 1RMs.
- No check claims to predict injury.
