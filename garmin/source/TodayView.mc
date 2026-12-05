import Toybox.Application;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.Math;
import Toybox.System;
import Toybox.Time;
import Toybox.Timer;
import Toybox.WatchUi;

using Toybox.Time.Gregorian;

// The list: events with their time, todos with a box (ticked with the start key), the event going
// on with a bar of how far it is, the days after under their name. The text of the selected row
// scrolls when it doesn't fit. The small round window has the time now, and the rows keep
// clear of it. The start key on an event shows it whole: when, how long, its title and its place.
class TodayView extends WatchUi.View {

    // Selected row and first row shown (indexes in rows)
    var sel = 0;
    var top = 0;
    // [0, index in the items] for an item, [1, day offset] for a day's name
    var rows = [];
    // The selected event shown whole (time, title, place)
    var detail = false;
    var tick = 0;
    var timer = null;
    // The selected row's text is wider than its room: redrawn at every tick
    var scrolls = false;

    var sTomorrow;
    var sWaiting;
    var sNothing;
    var sAllDay;
    var sDay;

    function initialize() {
        View.initialize();
        sTomorrow = WatchUi.loadResource(Rez.Strings.Tomorrow);
        sWaiting = WatchUi.loadResource(Rez.Strings.Waiting);
        sNothing = WatchUi.loadResource(Rez.Strings.Nothing);
        sAllDay = WatchUi.loadResource(Rez.Strings.AllDay);
        sDay = WatchUi.loadResource(Rez.Strings.DayLetter);
    }

    function onShow() {
        timer = new Timer.Timer();
        timer.start(method(:onTick), 250, true);
    }

    function onHide() {
        if (timer != null) {
            timer.stop();
            timer = null;
        }
    }

    function onTick() {
        tick++;
        // The clock and the progress bar every half minute; the list from the phone every five
        if (scrolls || tick % 120 == 0) {
            WatchUi.requestUpdate();
        }
        // Until the phone answers, asked again every five seconds
        var app = Application.getApp();
        if (tick % 1200 == 0 || (!app.fresh && tick % 20 == 0)) {
            app.requestData();
            WatchUi.requestUpdate();
        }
    }

    function build() {
        var app = Application.getApp();
        var items = app.items;
        var clock = System.getClockTime();
        var now = clock.hour * 60 + clock.min;
        rows = [];
        var g = 0;
        for (var i = 0; i < items.size(); i++) {
            var it = items[i];
            // An event of today over for a while is no longer listed (when the phone says so)
            if (app.past >= 0 && it[0] == 0 && it[1] == 0 && it[2] >= 0 && it[3] + app.past <= now) {
                continue;
            }
            if (it[0] != g) {
                g = it[0];
                rows.add([1, g]);
            }
            rows.add([0, i]);
        }
        if (sel >= rows.size()) {
            sel = rows.size() - 1;
        }
        if (sel < 0) {
            sel = 0;
        }
        // Never on a day's name
        if (rows.size() > 0 && rows[sel][0] == 1) {
            if (sel + 1 < rows.size()) {
                sel++;
            } else if (sel > 0) {
                sel--;
            }
        }
    }

    function move(d) {
        if (detail) {
            return;
        }
        var n = rows.size();
        var i = sel + d;
        while (i >= 0 && i < n && rows[i][0] == 1) {
            i += d;
        }
        if (i >= 0 && i < n) {
            sel = i;
            tick = 0;
        }
        WatchUi.requestUpdate();
    }

    // The start key: a todo is done (here at once, on the phone as soon as it hears), an event opens
    function select() {
        var app = Application.getApp();
        if (rows.size() == 0) {
            app.requestData();
            return;
        }
        var row = rows[sel];
        if (row[0] != 0) {
            return;
        }
        var it = app.items[row[1]];
        if (it[1] == 1) {
            it[1] = 2;
            app.keep();
            app.done(it[5]);
        } else if (it[1] == 2) {
            // Ticked by mistake: back to do (the phone takes the completion back)
            if (it[5].length() > 0) {
                it[1] = 1;
                app.keep();
                app.undo(it[5]);
            }
        } else if (it[1] == 0) {
            detail = !detail;
        }
        WatchUi.requestUpdate();
    }

    function dayName(g) {
        if (g == 1) {
            return sTomorrow;
        }
        var info = Gregorian.info(Time.now().add(new Time.Duration(g * 86400)), Time.FORMAT_MEDIUM);
        return info.day_of_week + " " + info.day;
    }

    // Left and right of a row h tall at y: inside the round screen, clear of the small window
    function bounds(w, y, h, sub) {
        var r = w / 2.0;
        var a = (y - r).abs();
        var c = (y + h - r).abs();
        var dy = a > c ? a : c;
        var half = 0;
        if (dy < r) {
            half = Math.sqrt(r * r - dy * dy);
        }
        var left = (r - half).toNumber() + 3;
        var right = (r + half).toNumber() - 3;
        if (sub != null && y < sub[1] + sub[3] + 2 && right > sub[0] - 4) {
            right = sub[0] - 4;
        }
        return [left, right];
    }

    function onUpdate(dc) {
        build();
        var w = dc.getWidth();
        var h = dc.getHeight();
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK);
        dc.clear();
        var app = Application.getApp();
        var items = app.items;
        var sub = null;
        if (WatchUi has :getSubscreen) {
            sub = WatchUi.getSubscreen();
        }
        // Where the small window is: nothing is drawn in it or under it
        var box = null;
        if (sub != null) {
            box = [sub.x, sub.y, sub.width, sub.height];
        } else if (w == 176) {
            // The Instinct's, when the watch doesn't say
            box = [113, 7, 62, 62];
        }
        var clock = System.getClockTime();
        var nowMin = clock.hour * 60 + clock.min;
        var font = Graphics.FONT_TINY;
        var small = Graphics.FONT_XTINY;
        var fh = dc.getFontHeight(font);
        var sh = dc.getFontHeight(small);
        var rowH = fh + 3;
        scrolls = false;

        // The day and the week's number beside the small window (on two short lines when one isn't
        // enough), cut where it begins;
        // the list starts under it, where the rows have the whole width
        var info = Gregorian.info(Time.now(), Time.FORMAT_MEDIUM);
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        var y0 = 20 + sh * 2 + 2;
        if (box != null && box[1] + box[3] + 3 > y0) {
            y0 = box[1] + box[3] + 3;
        }
        var headY = y0 - 3 - sh * 2;
        var heads = [info.day_of_week + " " + info.day, app.week > 0 ? "(w" + app.week.format("%d") + ")" : ""];
        // The day and the week on one line (the lower, wider one) when they fit there
        var oneLine = heads[0] + " " + heads[1];
        var lower = bounds(w, headY + sh, sh, box);
        if (dc.getTextWidthInPixels(oneLine, small) <= lower[1] - lower[0] - 4) {
            heads = ["", oneLine];
        }
        for (var i = 0; i < 2; i++) {
            var hy = headY + i * sh;
            var hb = bounds(w, hy, sh, box);
            if (hb[1] - hb[0] > 8) {
                dc.setClip(hb[0], hy, hb[1] - hb[0], sh);
                dc.drawText(hb[0] + 2, hy, small, heads[i], Graphics.TEXT_JUSTIFY_LEFT);
                dc.clearClip();
            }
        }

        // The time now in the small window, away from the times of the list (without a window, in
        // the header's second line), and a line between the header and the list
        var timeNow = hm(nowMin);
        if (box != null) {
            var tf = Graphics.FONT_SMALL;
            if (dc.getTextWidthInPixels(timeNow, tf) > box[2] - 10) {
                tf = dc.getTextWidthInPixels(timeNow, font) > box[2] - 10 ? small : font;
            }
            dc.drawText(box[0] + box[2] / 2, box[1] + box[3] / 2, tf, timeNow, Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
        } else {
            dc.drawText(w / 2, headY + sh, small, timeNow, Graphics.TEXT_JUSTIFY_CENTER);
        }
        var lb = bounds(w, y0 - 2, 1, null);
        dc.drawLine(lb[0], y0 - 2, box != null ? box[0] - 2 : lb[1], y0 - 2);

        if (detail && rows.size() > 0 && rows[sel][0] == 0) {
            drawDetail(dc, items[rows[sel][1]], w, y0, font, rowH, box);
            return;
        }
        detail = false;

        if (rows.size() == 0) {
            dc.drawText(w / 2, h / 2, small, app.fresh ? sNothing : sWaiting, Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
            if (!app.fresh) {
                // Where the request is: on its way, delivered to the phone, failed
                var marks = ["", "...", "OK", "ERR"];
                dc.drawText(w / 2, h / 2 + sh + 2, small, marks[app.sent], Graphics.TEXT_JUSTIFY_CENTER);
            }
            return;
        }

        var visible = (h - 6 - y0) / rowH;
        if (visible < 1) {
            visible = 1;
        }
        if (sel < top) {
            top = sel;
        }
        if (sel >= top + visible) {
            top = sel - visible + 1;
        }
        // The day's name above the first of its rows stays in sight
        if (top > 0 && top == sel && rows[sel - 1][0] == 1) {
            top = sel - 1;
        }
        if (top < 0) {
            top = 0;
        }
        var timeW = dc.getTextWidthInPixels("00:00", font);

        for (var r = 0; r < visible && top + r < rows.size(); r++) {
            var y = y0 + r * rowH;
            var b = bounds(w, y, rowH, box);
            var row = rows[top + r];
            if (row[0] == 1) {
                dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
                dc.drawText((b[0] + b[1]) / 2, y + 1, small, dayName(row[1]), Graphics.TEXT_JUSTIFY_CENTER);
                dc.drawLine(b[0], y + rowH - 1, b[1], y + rowH - 1);
                continue;
            }
            var it = items[row[1]];
            var selected = (top + r == sel);
            if (selected) {
                dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_WHITE);
                dc.fillRectangle(b[0], y, b[1] - b[0], rowH);
            }
            dc.setColor(selected ? Graphics.COLOR_BLACK : Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
            var x = b[0] + 2;
            var lateDays = (it[1] == 1 && it.size() > 7) ? it[7] : 0;
            if (lateDays > 0 || (it[1] == 1 && it[0] == 0 && it[2] >= 0 && it[2] < nowMin)) {
                // A todo past its time stands out: the days late (or today's time gone by) in a
                // filled box, the other way round from the row
                var mark = lateDays > 0 ? "+" + lateDays.format("%d") + sDay : hm(it[2]);
                var fg = selected ? Graphics.COLOR_BLACK : Graphics.COLOR_WHITE;
                var bg = selected ? Graphics.COLOR_WHITE : Graphics.COLOR_BLACK;
                dc.setColor(fg, fg);
                dc.fillRectangle(x - 1, y + 1, timeW + 2, rowH - 2);
                dc.setColor(bg, Graphics.COLOR_TRANSPARENT);
                dc.drawText(x + timeW / 2, y, font, mark, Graphics.TEXT_JUSTIFY_CENTER);
                dc.setColor(fg, Graphics.COLOR_TRANSPARENT);
                x += timeW + 4;
            } else if (it[2] >= 0) {
                dc.drawText(x, y, font, hm(it[2]), Graphics.TEXT_JUSTIFY_LEFT);
                x += timeW + 4;
            }
            if (it[1] != 0) {
                var by = y + (rowH - 9) / 2;
                dc.drawRectangle(x, by, 9, 9);
                if (it[1] == 2) {
                    dc.fillRectangle(x + 2, by + 2, 5, 5);
                }
                x += 13;
            }
            var room = b[1] - 2 - x;
            if (room < 4) {
                continue;
            }
            var title = it[4];
            var full = dc.getTextWidthInPixels(title, font);
            var off = 0;
            if (selected && full > room) {
                // A short wait, across to the end, a short wait, again
                scrolls = true;
                var over = full - room;
                var steps = over / 8 + 1;
                var t = tick % (steps + 10);
                off = (t - 4) * 8;
                if (off < 0) {
                    off = 0;
                }
                if (off > over) {
                    off = over;
                }
            }
            dc.setClip(x, y, room, rowH);
            dc.drawText(x - off, y, font, title, Graphics.TEXT_JUSTIFY_LEFT);
            dc.clearClip();
            if (it[1] == 2) {
                var len = full < room ? full : room;
                dc.drawLine(x, y + rowH / 2, x + len, y + rowH / 2);
            }
            // An event going on: how far it is
            if (it[1] == 0 && it[2] >= 0 && it[3] > it[2] && nowMin >= it[2] && nowMin < it[3]) {
                dc.drawLine(x, y + rowH - 2, x + room, y + rowH - 2);
                dc.fillRectangle(x, y + rowH - 3, room * (nowMin - it[2]) / (it[3] - it[2]), 3);
            }
        }
    }

    function drawDetail(dc, it, w, y, font, rowH, sub) {
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        var when = sAllDay;
        if (it[2] >= 0) {
            when = hm(it[2]);
            if (it[3] > it[2]) {
                // Until when and how long: "9:00-10:30 1h30"
                var len = it[3] - it[2];
                var dur = len < 60 ? len.format("%d") + "m" : (len / 60).format("%d") + "h" + (len % 60 > 0 ? (len % 60).format("%02d") : "");
                when = when + "-" + hm(it[3]) + " " + dur;
            }
        }
        var b = bounds(w, y, rowH, sub);
        dc.setClip(b[0], y, b[1] - b[0], rowH);
        dc.drawText(b[0] + 2, y, font, when, Graphics.TEXT_JUSTIFY_LEFT);
        dc.clearClip();
        dc.drawLine(b[0], y + rowH - 1, b[1], y + rowH - 1);
        var place = it.size() > 6 ? it[6] : "";
        var h = dc.getHeight();
        // As many lines as fit under the time; the place keeps up to two of them
        var lines = (h - 4 - (y + rowH + 1)) / rowH;
        var forPlace = place.length() > 0 ? (lines > 4 ? 2 : 1) : 0;
        var forTitle = lines - forPlace > 1 ? lines - forPlace : 1;
        y = drawWrapped(dc, it[4], font, y + rowH + 1, rowH, sub, w, forTitle);
        if (forPlace > 0) {
            var pb = bounds(w, y + 1, 1, sub);
            dc.drawLine(pb[0] + 2, y + 1, pb[0] + 14, y + 1);
            drawWrapped(dc, place, font, y + 2, rowH, sub, w, forPlace);
        }
    }

    // text on up to max lines from y, each as wide as the screen is there; returns the y after them
    function drawWrapped(dc, text, font, y, rowH, sub, w, max) {
        var rest = text;
        var n = 0;
        while (rest.length() > 0 && n < max) {
            var b = bounds(w, y, rowH, sub);
            var room = b[1] - b[0] - 4;
            var line = rest;
            if (dc.getTextWidthInPixels(rest, font) > room) {
                // Cut at the last space that fits, else where the room ends
                var cut = 0;
                var space = -1;
                for (var i = 1; i <= rest.length(); i++) {
                    if (dc.getTextWidthInPixels(rest.substring(0, i), font) > room) {
                        break;
                    }
                    cut = i;
                    if (rest.substring(i - 1, i).equals(" ")) {
                        space = i;
                    }
                }
                if (space > 0) {
                    cut = space;
                }
                if (cut == 0) {
                    cut = 1;
                }
                line = rest.substring(0, cut);
                rest = rest.substring(cut, rest.length());
            } else {
                rest = "";
            }
            dc.drawText(b[0] + 2, y, font, line, Graphics.TEXT_JUSTIFY_LEFT);
            y += rowH;
            n++;
        }
        return y;
    }
}

// Up and down move along the list, start ticks a todo or opens an event, back closes it (or the app).
class TodayDelegate extends WatchUi.BehaviorDelegate {

    var view;

    function initialize(v) {
        BehaviorDelegate.initialize();
        view = v;
    }

    function onNextPage() {
        view.move(1);
        return true;
    }

    function onPreviousPage() {
        view.move(-1);
        return true;
    }

    function onSelect() {
        view.select();
        return true;
    }

    function onBack() {
        if (view.detail) {
            view.detail = false;
            WatchUi.requestUpdate();
            return true;
        }
        return false;
    }
}
