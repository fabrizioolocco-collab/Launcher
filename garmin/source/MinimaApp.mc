import Toybox.Application;
import Toybox.Communications;
import Toybox.Graphics;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.WatchUi;

using Toybox.Application.Storage;
using Toybox.Background;
using Toybox.Complications;

// MinimaLauncher on the wrist: opens straight on the day's events and todos, as the phone's
// calendar widget shows them. The launcher sends them when asked ({"t" => "get"}) and by itself
// now and then (kept by the background service, for the glance), and marks a todo done when told
// ({"t" => "done", "id" => ...}), all through Garmin Connect.
(:glance, :background)
class MinimaApp extends Application.AppBase {

    // Rows from the phone: [day offset, kind (0 event, 1 todo, 2 todo done), start minute or -1,
    // end minute or -1, title, todo id, place, days late]
    var items = [];
    // The week's number, as the phone counts it (0: not known)
    var week = 0;
    // The phone's words for "nothing left to do"
    var nothing = "-";
    // Minutes after which an event that is over leaves the list (-1: it stays)
    var past = -1;
    // The phone answered since the app opened (else the rows are the ones kept from before)
    var fresh = false;
    // The last request to the phone: 0 not sent yet, 1 on its way, 2 delivered, 3 failed
    var sent = 0;

    function initialize() {
        AppBase.initialize();
    }

    function onStart(state) {
        load();
    }

    // What the phone sent earlier today (nothing from the days before: it would be another day's list)
    function load() {
        var day = Storage.getValue("t");
        if (day != null && day == Time.today().value()) {
            var saved = Storage.getValue("i");
            if (saved != null) {
                items = saved;
                var w = Storage.getValue("w");
                week = w != null ? w : 0;
                var n = Storage.getValue("n");
                nothing = n != null ? n : "-";
                var p = Storage.getValue("p");
                past = p != null ? p : -1;
                return true;
            }
        }
        return false;
    }

    function take(data) {
        if (data instanceof Lang.Dictionary && data["i"] != null) {
            items = data["i"];
            if (data["w"] != null) {
                week = data["w"];
            }
            if (data["n"] != null) {
                nothing = data["n"];
            }
            past = data["p"] != null ? data["p"] : -1;
            fresh = true;
            keep();
            publishNext(data);
            WatchUi.requestUpdate();
        }
    }

    function onPhone(msg) {
        take(msg.data);
    }

    // From the background service: the phone sent the list while the app was closed
    function onBackgroundData(data) {
        take(data);
    }

    function keep() {
        Storage.setValue("i", items);
        Storage.setValue("w", week);
        Storage.setValue("n", nothing);
        Storage.setValue("p", past);
        Storage.setValue("t", Time.today().value());
    }

    function requestData() {
        sent = 1;
        Communications.transmit({ "t" => "get" }, null, new RequestListener());
    }

    function done(id) {
        Communications.transmit({ "t" => "done", "id" => id }, null, new QuietListener());
    }

    function undo(id) {
        Communications.transmit({ "t" => "undo", "id" => id }, null, new QuietListener());
    }

    // The phone's messages wake the background service when the app isn't open
    function listenInBackground() {
        if ((Toybox has :Background) && (Background has :registerForPhoneAppMessageEvent)) {
            Background.registerForPhoneAppMessageEvent();
        }
    }

    function getInitialView() {
        listenInBackground();
        Communications.registerForPhoneAppMessages(method(:onPhone));
        requestData();
        var view = new TodayView();
        return [view, new TodayDelegate(view)];
    }

    function getGlanceView() {
        return [new MinimaGlance()];
    }

    function getServiceDelegate() {
        return [new PhoneService()];
    }
}

// Woken by a message from the phone while the app is closed: hands the list over to be kept.
(:background)
class PhoneService extends System.ServiceDelegate {

    function initialize() {
        ServiceDelegate.initialize();
    }

    function onPhoneAppMessage(msg) {
        var data = msg.data;
        publishNext(data);
        // Kept at once, for the glance (which may not be told what the service hands over)
        try {
            if (data instanceof Lang.Dictionary && data["i"] != null) {
                Storage.setValue("i", data["i"]);
                Storage.setValue("w", data["w"] != null ? data["w"] : 0);
                Storage.setValue("n", data["n"] != null ? data["n"] : "-");
                Storage.setValue("p", data["p"] != null ? data["p"] : -1);
                Storage.setValue("t", Time.today().value());
            }
        } catch (e) {
        }
        Background.exit(data);
    }
}

// In the watch's list of glances: the event going on and until when ("> 12:30"); else the next event
// or todo with a time and how long until it ("-42 min"); else the first todo left and how many;
// else the phone's words for nothing left to do.
(:glance)
class MinimaGlance extends WatchUi.GlanceView {

    function initialize() {
        GlanceView.initialize();
    }

    // No words from the resources here (a glance may not have them): the phone's, or none
    function onUpdate(dc) {
        try {
            draw(dc);
        } catch (e) {
            dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
            dc.drawText(0, dc.getHeight() / 2, Graphics.FONT_GLANCE, "Minima", Graphics.TEXT_JUSTIFY_LEFT | Graphics.TEXT_JUSTIFY_VCENTER);
        }
    }

    function draw(dc) {
        var app = Application.getApp();
        var h = dc.getHeight();
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        var font = Graphics.FONT_GLANCE;
        var fh = dc.getFontHeight(font);
        if (!app.load()) {
            dc.drawText(0, h / 2 - fh, font, "Minima", Graphics.TEXT_JUSTIFY_LEFT);
            dc.drawText(0, h / 2, font, "...", Graphics.TEXT_JUSTIFY_LEFT);
            return;
        }
        var items = app.items;
        var clock = System.getClockTime();
        var now = clock.hour * 60 + clock.min;
        var next = null;
        var going = null;
        var first = null;
        var todos = 0;
        for (var i = 0; i < items.size(); i++) {
            var it = items[i];
            if (it[0] != 0 || it[1] == 2) {
                continue;
            }
            if (it[1] == 1) {
                todos++;
                if (first == null) {
                    first = it;
                }
            }
            var isLate = it.size() > 7 && it[7] > 0;
            if (it[2] < 0 || isLate) {
                continue;
            }
            if (going == null && it[1] == 0 && it[2] <= now && it[3] > now) {
                going = it;
            } else if (next == null && it[2] > now) {
                next = it;
            }
        }
        // The event that is on, else the next thing with a time, else the first todo left
        var line1 = app.nothing;
        var line2 = "";
        if (going != null) {
            line1 = going[4];
            line2 = "> " + hm(going[3]);
        } else if (next != null) {
            line1 = hm(next[2]) + " " + next[4];
            var left = next[2] - now;
            if (left < 60) {
                line2 = "-" + left.format("%d") + " min";
            } else {
                line2 = "-" + (left / 60).format("%d") + "h" + (left % 60).format("%02d");
            }
        } else if (first != null) {
            line1 = first[4];
            line2 = todos.format("%d") + " ToDo";
        }
        if (line2.length() == 0) {
            dc.drawText(0, h / 2 - fh / 2, font, line1, Graphics.TEXT_JUSTIFY_LEFT);
        } else {
            dc.drawText(0, h / 2 - fh, font, line1, Graphics.TEXT_JUSTIFY_LEFT);
            dc.drawText(0, h / 2, font, line2, Graphics.TEXT_JUSTIFY_LEFT);
        }
    }
}

// For the watch faces that show other apps' data (a complication): the next event or todo of the day
// with its time, else the first todo left, else the phone's words for "nothing left to do".
(:glance, :background)
function publishNext(data) {
    if (!(Toybox has :Complications) || !(data instanceof Lang.Dictionary) || data["i"] == null) {
        return;
    }
    var items = data["i"];
    var clock = System.getClockTime();
    var now = clock.hour * 60 + clock.min;
    var next = null;
    var going = null;
    var todo = null;
    for (var i = 0; i < items.size(); i++) {
        var it = items[i];
        if (it[0] != 0 || it[1] == 2) {
            continue;
        }
        if (it[1] == 1 && todo == null) {
            todo = it;
        }
        if (it[2] > now && next == null) {
            next = it;
        } else if (it[1] == 0 && it[2] >= 0 && it[2] <= now && it[3] > now && going == null) {
            going = it;
        }
    }
    var text = data["n"] != null ? data["n"] : "-";
    if (next != null) {
        text = hm(next[2]) + " " + next[4];
    } else if (going != null) {
        text = going[4];
    } else if (todo != null) {
        text = todo[4];
    }
    try {
        Complications.updateComplication(0, { :value => text });
    } catch (e) {
    }
}

(:glance, :background)
function hm(min) {
    return (min / 60).format("%d") + ":" + (min % 60).format("%02d");
}

// A message that doesn't get through is asked again by the next refresh.
class QuietListener extends Communications.ConnectionListener {

    function initialize() {
        ConnectionListener.initialize();
    }

    function onComplete() {
    }

    function onError() {
    }
}

// The request for the list: the waiting screen says whether it reached the phone.
class RequestListener extends Communications.ConnectionListener {

    function initialize() {
        ConnectionListener.initialize();
    }

    function onComplete() {
        Application.getApp().sent = 2;
        WatchUi.requestUpdate();
    }

    function onError() {
        Application.getApp().sent = 3;
        WatchUi.requestUpdate();
    }
}
