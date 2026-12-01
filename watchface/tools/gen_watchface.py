#!/usr/bin/env python3
"""Generates res/raw/watchface.xml for the "photo" (Photo Face) and "my" (My Face template) variants.

Color slots: 0 time, 1 accent (date + watch ring), 2 phone ring, 3 labels/icons, 4 ring track.
Optional parts are wrapped in <!--OPT:name--> ... <!--/OPT:name--> markers; WristLoad's face maker
removes the ones the user switched off: date, watch, phone, heart, steps.
"""
import os

THEMES = [
    ("jade", "@string/theme_jade", ["#FFFFF6E3", "#FFF4C542", "#FFE5484D", "#FFEAF6F0", "#4434A07E"]),
    ("clean", "@string/theme_clean", ["#FFFFFFFF", "#FFFFFFFF", "#FF8AB4F8", "#E6FFFFFF", "#33FFFFFF"]),
]
PHOTO_THEME_PLACEHOLDER = ["#FFFEFEFE", "#FFFDFDFD", "#FFFCFCFC", "#FFFBFBFB", "#55FAFAFA"]

C = lambda i: f"[CONFIGURATION.theme.{i}]"
TIME_FONT, TEXT_FONT = "poppins_semibold", "poppins_semibold"
RING_W = 5
# Size tokens: WristLoad's face maker swaps these for the chosen text size (FaceStyle in FaceMaker.kt).
# Keep them unique among size="" values.
TIME_SIZE, DATE_SIZE, LABEL_SIZE = 111, 23, 19
ICON = 22          # icon size
BAND_Y = 208       # top of the middle band (battery labels, heart/steps)


def opt(name, body):
    return f"\n<!--OPT:{name}-->{body}\n<!--/OPT:{name}-->"


def scrim(y, h, top_dark):  # noqa: E302
    sy, ey = (h, 0) if top_dark else (0, h)
    return f'''
          <PartDraw x="0" y="{y}" width="450" height="{h}" name="scrim">
            <Rectangle x="0" y="0" width="450" height="{h}">
              <Fill color="#FFFFFFFF">
                <LinearGradient startX="225" startY="{sy}" endX="225" endY="{ey}" colors="#00000000 #A6000000" positions="0 1"/>
              </Fill>
            </Rectangle>
            <Variant mode="AMBIENT" target="alpha" value="0"/>
          </PartDraw>'''


def clock(y):
    return f'''
          <DigitalClock x="0" y="{y}" width="450" height="170">
            <TimeText x="0" y="0" width="450" height="170" format="hh:mm" hourFormat="SYNC_TO_DEVICE" align="CENTER">
              <Font family="{TIME_FONT}" size="{TIME_SIZE}" color="{C(0)}"/>
            </TimeText>
          </DigitalClock>'''


def date(y):
    return opt("date", f'''
          <PartText x="60" y="{y}" width="330" height="40" name="date">
            <Text align="CENTER">
              <Font family="{TEXT_FONT}" size="{DATE_SIZE}" color="{C(1)}">
                <Upper><Template>%s · %s %d<Parameter expression="[DAY_OF_WEEK_S]"/><Parameter expression="[MONTH_S]"/><Parameter expression="[DAY]"/></Template></Upper>
              </Font>
            </Text>
          </PartText>''')


def arc(cx, start, end, color, direction, fill_expr=None):
    t = f'\n              <Transform target="endAngle" value="{fill_expr}"/>' if fill_expr else ""
    return f'''
            <Arc centerX="{cx}" centerY="225" width="426" height="426" startAngle="{start}" endAngle="{end}" direction="{direction}">{t}
              <Stroke color="{color}" thickness="{RING_W}" cap="ROUND"/>
            </Arc>'''


def battery_label(x, y, w, align, icon, text_template, params):
    p = "".join(f'<Parameter expression="{e}"/>' for e in params)
    icon_x = x if align == "START" else x + w - ICON
    return f'''
          <PartImage x="{icon_x}" y="{y}" width="{ICON}" height="{ICON}" name="{icon}" tintColor="{C(3)}">
            <Image resource="{icon}"/>
          </PartImage>
          <PartText x="{x}" y="{y + ICON + 2}" width="{w}" height="30" name="{icon}_pct">
            <Text align="{align}">
              <Font family="{TEXT_FONT}" size="{LABEL_SIZE}" color="{C(3)}"><Template>{text_template}{p}</Template></Font>
            </Text>
          </PartText>'''


def extra_chip(icon):
    # Fixed icon (not the provider's image): some providers send none, which can stop the face loading.
    return f'''
          <Group x="0" y="0" width="110" height="34" name="chip">
            <PartImage x="0" y="6" width="{ICON}" height="{ICON}" name="chipIcon" tintColor="{C(3)}">
              <Image resource="{icon}"/>
            </PartImage>
            <PartText x="{ICON + 5}" y="0" width="{110 - ICON - 5}" height="34" name="chipText">
              <Text align="START">
                <Font family="{TEXT_FONT}" size="{LABEL_SIZE}" color="{C(3)}"><Template>%s<Parameter expression="[COMPLICATION.TEXT]"/></Template></Font>
              </Text>
            </PartText>
          </Group>'''


def extra_slot(slot_id, name, provider, x):
    chip = extra_chip("ic_heart" if name == "heart" else "ic_steps")
    return opt(name, f'''
    <ComplicationSlot slotId="{slot_id}" displayName="@string/slot_extra{slot_id}" x="{x}" y="{BAND_Y + 14}" width="110" height="34"
        supportedTypes="SHORT_TEXT RANGED_VALUE" isCustomizable="TRUE">
      <DefaultProviderPolicy defaultSystemProvider="{provider}" defaultSystemProviderType="SHORT_TEXT"/>
      <BoundingBox x="0" y="0" width="110" height="34"/>
      <Complication type="SHORT_TEXT">{chip}
      </Complication>
      <Complication type="RANGED_VALUE">{chip}
      </Complication>
    </ComplicationSlot>''')


def build(variant):
    themes_list = list(THEMES)
    if variant == "my":
        themes_list = [("photo", "@string/theme_photo", PHOTO_THEME_PLACEHOLDER)] + themes_list
    themes = "\n".join(f'      <ColorOption id="{i}" displayName="{n}" colors="{" ".join(c)}"/>' for i, n, c in themes_list)
    photos_cfg = '\n    <PhotosConfiguration id="photo" configType="SINGLE"/>' if variant == "photo" else ""
    background = ('<Photos source="[CONFIGURATION.photo]" defaultImageResource="default_bg"/>' if variant == "photo"
                  else '<Image resource="user_bg"/>')
    watch = opt("watch", f'''
    <PartDraw x="0" y="0" width="450" height="450" name="watchRing">{arc(225, 200, 340, C(4), "CLOCKWISE")}{arc(225, 200, 340, C(1), "CLOCKWISE", "200 + 140 * clamp([BATTERY_PERCENT], 0, 100) / 100")}
      <Variant mode="AMBIENT" target="alpha" value="140"/>
    </PartDraw>
    <Group x="0" y="0" width="450" height="450" name="watchLabel">{battery_label(30, BAND_Y, 90, "START", "ic_watch", "%d%%", ["[BATTERY_PERCENT]"])}
    </Group>''')
    phone = opt("phone", f'''
    <ComplicationSlot slotId="0" displayName="@string/slot_phone" x="225" y="0" width="225" height="450"
        supportedTypes="RANGED_VALUE SHORT_TEXT" isCustomizable="TRUE">
      <DefaultProviderPolicy defaultSystemProvider="EMPTY" defaultSystemProviderType="RANGED_VALUE"
          primaryProvider="com.elisalas.wristload/com.elisalas.wristload.wear.PhoneBatteryComplicationService"
          primaryProviderType="RANGED_VALUE"/>
      <BoundingBox x="105" y="196" width="100" height="76"/>
      <Complication type="RANGED_VALUE">
        <PartDraw x="0" y="0" width="225" height="450" name="phoneRing">{arc(0, 160, 20, C(4), "COUNTER_CLOCKWISE")}{arc(0, 160, 20, C(2), "COUNTER_CLOCKWISE", "160 - 140 * clamp(([COMPLICATION.RANGED_VALUE_VALUE] - [COMPLICATION.RANGED_VALUE_MIN]) / ([COMPLICATION.RANGED_VALUE_MAX] - [COMPLICATION.RANGED_VALUE_MIN] + 0.001), 0, 1)")}
          <Variant mode="AMBIENT" target="alpha" value="140"/>
        </PartDraw>
        <Group x="0" y="0" width="225" height="450" name="phoneLabel">{battery_label(105, BAND_Y, 90, "END", "ic_phone", "%s", ["[COMPLICATION.TEXT]"])}
        </Group>
      </Complication>
      <Complication type="SHORT_TEXT">
        <Group x="0" y="0" width="225" height="450" name="phoneText">{battery_label(105, BAND_Y, 90, "END", "ic_phone", "%s", ["[COMPLICATION.TEXT]"])}
        </Group>
      </Complication>
    </ComplicationSlot>''')
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by watchface/tools/gen_watchface.py — edit that, not this. -->
<WatchFace width="450" height="450" clipShape="CIRCLE">
  <Metadata key="CLOCK_TYPE" value="DIGITAL"/>
  <Metadata key="PREVIEW_TIME" value="10:08:32"/>
  <UserConfigurations>{photos_cfg}
    <ColorConfiguration id="theme" displayName="@string/cfg_theme" defaultValue="{themes_list[0][0]}">
{themes}
    </ColorConfiguration>
    <ListConfiguration id="layout" displayName="@string/cfg_layout" defaultValue="bottom">
      <ListOption id="bottom" displayName="@string/layout_bottom"/>
      <ListOption id="top" displayName="@string/layout_top"/>
    </ListConfiguration>
  </UserConfigurations>

  <Scene backgroundColor="#FF000000">
    <PartImage x="0" y="0" width="450" height="450" name="photo">
      {background}
      <Variant mode="AMBIENT" target="alpha" value="0"/>
    </PartImage>

    <ListConfiguration id="layout">
      <ListOption id="bottom">
        <Group x="0" y="0" width="450" height="450" name="bottomLayout">{scrim(180, 270, top_dark=False)}{clock(230)}{date(372)}
        </Group>
      </ListOption>
      <ListOption id="top">
        <Group x="0" y="0" width="450" height="450" name="topLayout">{scrim(0, 270, top_dark=True)}{date(36)}{clock(68)}
        </Group>
      </ListOption>
    </ListConfiguration>
{watch}
{phone}
{extra_slot(1, "heart", "HEART_RATE", 110)}
{extra_slot(2, "steps", "STEP_COUNT", 230)}
  </Scene>
</WatchFace>
'''


if __name__ == "__main__":
    for variant in ("photo", "my"):
        out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", variant, "res", "raw", "watchface.xml")
        os.makedirs(os.path.dirname(out), exist_ok=True)
        with open(out, "w") as f:
            f.write(build(variant))
        print("wrote", os.path.normpath(out))
