import Toybox.Application;
import Toybox.Communications;
import Toybox.Lang;
import Toybox.Time;
import Toybox.WatchUi;

using Toybox.Application.Storage;

// MinimaLauncher on the wrist: opens straight on the day's events and todos, as the phone's
// calendar widget shows them. The launcher sends them when asked ({"t" => "get"}) and marks a
// todo done when told ({"t" => "done", "id" => ...}), all through Garmin Connect.
class MinimaApp extends Application.AppBase {

    // Rows from the phone: [day offset, kind (0 event, 1 todo, 2 todo done), start minute or -1,
    // end minute or -1, title, todo id, place]
    var items = [];
    // The phone answered since the app opened (else the rows are the ones kept from before)
    var fresh = false;
    // The last request to the phone: 0 not sent yet, 1 on its way, 2 delivered, 3 failed
    var sent = 0;

    function initialize() {
        AppBase.initialize();
    }

    function onStart(state) {
        // What the phone sent earlier today shows at once, until it answers again
        var day = Storage.getValue("t");
        if (day != null && day == Time.today().value()) {
            var saved = Storage.getValue("i");
            if (saved != null) {
                items = saved;
            }
        }
        Communications.registerForPhoneAppMessages(method(:onPhone));
        requestData();
    }

    function onPhone(msg) {
        var data = msg.data;
        if (data instanceof Lang.Dictionary && data["i"] != null) {
            items = data["i"];
            fresh = true;
            keep();
            WatchUi.requestUpdate();
        }
    }

    function keep() {
        Storage.setValue("i", items);
        Storage.setValue("t", Time.today().value());
    }

    function requestData() {
        sent = 1;
        Communications.transmit({ "t" => "get" }, null, new RequestListener());
    }

    function done(id) {
        Communications.transmit({ "t" => "done", "id" => id }, null, new QuietListener());
    }

    function getInitialView() {
        var view = new TodayView();
        return [view, new TodayDelegate(view)];
    }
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
