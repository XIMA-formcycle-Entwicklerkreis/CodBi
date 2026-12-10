(function ($) {

  $(document).ready(function () {

    // ── E-Mail Felder ──────────────────────────────────────────────
    var $email1 = $('[data-name="tfEMail"]');
    var $email2 = $('[data-name="tfEMailWiederholt"]');

    if ($email1.length && $email2.length) {

      $email2.errorFunc(function () {
        var val1 = $email1.val();
        var val2 = $email2.val();
        if (val1 !== "" && val2 !== "" && val1 !== val2) {
          return "Die eingegebenen E-Mail-Adressen stimmen nicht überein.";
        }
        return "";
      });

      $email2.on('blur', function () {
        $email2.trigger('validate');
      });

    }
  });

})(jQuery);



/* ==========================================================================
 * Upload Wirtschaftsplan je Eigenbetrieb – Container wiederholen
 * --------------------------------------------------------------------------
 * Daten      : CSV-Datenquelle "KA_Gemeinden_Eigenbetriebe" (mit Kopfzeile: Spalten "Gemeinde", "Eigenbetrieb")
 * Auslöser   : selGemeinde
 * Ziel       : divEigenbetriebeUploadbereich (wiederholbarer Container) – genau eine
 *              Wiederholung je Eigenbetrieb der gewählten Gemeinde
 * Titel      : Label von selWirtschaftsplan = "Wirtschaftsplan <Eigenbetrieb>"
 * selAnlage  : Die feste Option "Wirtschaftsplan Eigenbetrieb" wird ersetzt durch je eine
 *              Option "Wirtschaftsplan <Eigenbetrieb>" für jeden Eigenbetrieb, dessen
 *              Wirtschaftsplan noch offen ist.
 *              Im Status "Nachreichen" ist die Checkliste nicht mehr im Formular; was noch
 *              offen ist, steht deshalb in der Variable tfOffenListe.
 * Offene Liste: tfOffenListe enthält alles, was noch nachzureichen ist (Wirtschaftspläne
 *              und Checklistenpunkte mit "Nachreichen"; "Niederschrift" ergänzt der Workflow,
 *              wenn beim Absenden keine hochgeladen wurde), getrennt durch "; ".
 *              - Klick auf btnAbsenden: aus der (dann finalen) Checkliste berechnet.
 *              - Beim Öffnen zum Nachreichen: Der Bereich wird zurückgesetzt (eine leere Zeile,
 *                keine früheren Dateien oder Auswahlen). selAnlage zeigt nur noch die Punkte
 *                der Liste an ("Sonstiges" ist immer wählbar).
 *              - Klick auf btnAktualisieren: gewählte Anlagen werden aus tfOffenListe entfernt
 *                und in tfNachgereicht geschrieben (für die Mails).
 *              Der Workflow sendet seine Erinnerung, solange tfOffenListe nicht leer ist.
 * Variablen  : Im Variablen-Bereich des Designers angelegt (NICHT "Nur Server", sonst
 *              kein Zugriff per JavaScript). Das Skript befüllt sie, sperren oder
 *              ausblenden ist nicht nötig:
 *              - tfAnzahlEigenbetriebe: steuert die Wiederholungen des Containers
 *                divEigenbetriebeUploadbereich ("Element wdh.")
 *              - tfOffenListe: alle offenen Unterlagen (leer = alles nachgereicht)
 *              - tfNachgereicht: Anlagen, die im letzten Durchgang nachgereicht wurden
 *              - tfEigenbetriebeListe (Namen) und tfWirtschaftsplanStatus ("Name: Status"):
 *                der Workflow gibt sie in der Kommunalamts-Mail aus
 *              - Haushaltsjahr: wird für die Upload-Dateinamen verwendet
 *
 * Upload-Dateinamen:
 *  - divEigenbetriebeUploadbereich : "Haushalt <Gemeinde> <Haushaltsjahr> Eigenbetrieb <Eigenbetrieb>"
 *  - divUnterlagenNachreichen     : "Haushalt <Gemeinde> <Haushaltsjahr> Nachreichung <selAnlage-Text>"
 *
 * Validierung (ergänzt):
 *  1) Wirtschaftsplan je Eigenbetrieb
 *     In einer Wiederholung von divEigenbetriebeUploadbereich dürfen selWirtschaftsplan
 *     und uplWirtschaftsplan nicht gleichzeitig "Nachreichen" und eine Datei enthalten.
 *     Ist beides der Fall, zeigen BEIDE Felder der Zeile eine deutsche Fehlermeldung.
 *     Die Prüfung ist als errorFunc am Radio-Feld und am Upload hinterlegt, blockiert also
 *     auch das Absenden. Bei Änderung am Radio bzw. an der Datei wird die Zeile sofort
 *     neu geprüft; beim Öffnen eines gespeicherten Formulars werden bestehende Konflikte
 *     sofort angezeigt.
 *  2) selAnlage in divUnterlagenNachreichen
 *     Wird dieselbe Anlage in mehr als einer sichtbaren Wiederholung gewählt, zeigen ALLE
 *     betroffenen selAnlage-Felder eine Fehlermeldung. Wird eine der doppelten Zeilen
 *     entfernt (delRow oder Fallback per MutationObserver), verschwindet die Meldung bei
 *     den verbleibenden Feldern, sobald die Auswahl dort eindeutig ist.
 *     Über CFG.dublettenErlaubt lassen sich Optionen freigeben, die mehrfach vorkommen
 *     dürfen (standardmäßig keine).
 *
 * Abhängigkeiten (bei FORMCYCLE-Updates prüfen):
 *  - jQuery.fn.dynamic("getRowSize" / "setRowSize")  (FORMCYCLE JS-API)
 *  - jQuery.fn.visible / getContainer / getLabel / clear  (FORMCYCLE JS-API)
 *  - jQuery.fn.errorFunc / setError / validate  (FORMCYCLE JS-API)
 *  - Events addRow / delRow (jQuery-Formularereignisse), ready
 *  - Event xm-file-changed (Datei über die FORMCYCLE-Oberfläche entfernt)
 *  - Die Buttons tragen ihren Namen (btnAbsenden, btnAktualisieren) im name- bzw. data-name-Attribut
 *  - Wiederholungen liegen in div.dynamic-row, Kopien tragen data-org-name
 *  - Variablen sind im Browser versteckte Eingabefelder, Zugriff über ihren Namen
 *  - XFC_METADATA.urls.datasource_csv, Antwort { success, returnValue: [...] }
 *  - Upload-Dateinamen: DataTransfer + File-Konstruktor (moderne Browser)
 * ========================================================================== */
(function ($) {
  'use strict';

  /* ======================================================================
   * Konfiguration
   * ==================================================================== */
  var CFG = {
    // Datenquelle
    datenquelle: 'KA_Gemeinden_Eigenbetriebe',
    spalteGemeinde: 'Gemeinde',
    spalteEigenbetrieb: 'Eigenbetrieb',
    ladeVersucheMax: 2,
    ladeWartezeitMs: 1500,

    // Formularelemente (Namen aus dem Designer)
    gemeinde: 'selGemeinde',
    container: 'divEigenbetriebeUploadbereich',
    wirtschaftsplanFeld: 'selWirtschaftsplan', // Radio-Auswahl je Eigenbetrieb; dessen Label wird beschriftet
    uploadFeld: 'uplWirtschaftsplan',           // Upload je Eigenbetrieb (gleiche Wiederholung)
    nachreichenWert: 'Nachreichen',
    anlage: 'selAnlage',
    anlageOption: 'Wirtschaftsplan Eigenbetrieb', // feste Option, wird durch Eigenbetriebe ersetzt

    // Variablen (Namen aus dem Variablen-Bereich des Designers)
    anzahlVariable: 'tfAnzahlEigenbetriebe',
    absendenButton: 'btnAbsenden',                   // Klick → tfOffenListe aus der Checkliste berechnen
    aktualisierenButton: 'btnAktualisieren',         // Klick → gewählte Anlagen aus tfOffenListe entfernen
    nachreichenContainer: 'divUnterlagenNachreichen', // wiederholbarer Container: Datei + Anlage je Zeile (wird beim Öffnen zurückgesetzt)
    nachreichenUploadFeld: 'uplNeueAnlage',          // [+] Upload-Feld im Nachreichen-Container
    nachgereichtVariable: 'tfNachgereicht',          // nur die in diesem Durchgang nachgereichten Anlagen (für Mails)
    offenListe: 'tfOffenListe',                      // alle offenen Unterlagen (leer = alles nachgereicht)
    eigenbetriebeListeVariable: 'tfEigenbetriebeListe', // Namen der Eigenbetriebe (für die Kommunalamts-Mail)
    statusVariable: 'tfWirtschaftsplanStatus',       // "Name: Vorhanden/Nachreichen" je Eigenbetrieb
    haushaltsjahrVariable: 'Haushaltsjahr',          // [+] Formularvariable für den Dateinamen
    listenTrenner: '; ',
    keineText: 'Keine',

    // [+] Upload-Dateinamen: siehe dateiNameEigenbetriebe() / dateiNameNachreichen().
    // dateiNameTrenner wird nur für die laufende Nummer bei mehreren Dateien je Feld genutzt (_2, _3 …).
    dateiNameTrenner: '_',

    // Checkliste: Feldname → Optionstext in selAnlage (Text = Anzeige, nicht der interne Wert)
    checkliste: [
      { feld: 'selVorbericht',             text: 'Vorbericht (§ 6 GemHVO)' },
      { feld: 'selLiquiditaetsentwicklung', text: 'Liquiditätsentwicklung' },
      { feld: 'selRuecklagen',             text: 'Übersicht Rücklagen' },
      { feld: 'selVerpflichtungserm',      text: 'Verpflichtungsermächtigungen' },
      { feld: 'selWeitere_Uebersichten',   text: 'Schuldenübersicht' },
      { feld: 'selKennzahlen',             text: 'Kennzahlen Leistungsfähigkeit' }
    ],

    // Einträge in tfOffenListe, die nicht das Skript, sondern der Workflow setzt (Upload-Feld ohne
    // Vorhanden/Nachreichen-Auswahl); sie gehören zur Liste und verschwinden, wenn sie erledigt sind
    workflowEintraege: ['Niederschrift'],

    // [+] Validierung
    // Werte (option value) von selAnlage, die absichtlich mehrfach gewählt werden dürfen.
    // Beispiel: ['Sonstiges'] – standardmäßig ist jede Doppelung ein Fehler.
    dublettenErlaubt: [],
    konfliktText: 'Es ist eine Datei hinterlegt, obwohl "Nachreichen" gewählt ist. ' +
                  'Bitte entfernen Sie die Datei oder wählen Sie "Vorhanden".',
    dubletteText: 'Diese Anlage ist bereits in einer anderen Zeile ausgewählt. ' +
                  'Bitte wählen Sie eine andere Anlage oder entfernen Sie die doppelte Zeile.',

    // Texte
    titelPraefix: 'Wirtschaftsplan ',
    fehlerText: 'Die Eigenbetriebe konnten nicht geladen werden. Bitte laden Sie die Seite neu.'
  };

  // { "Bad Buchau": ["Touristikmarketing", ...], ... } – erst nach dem Laden gesetzt
  var datenquelleGemeinde = null;

  // Optionstexte für selAnlage, je ein Eintrag pro Eigenbetrieb mit "Nachreichen"
  var anlageTexte = null;

  var nachreichenStatus = false;

  // Der Nachreichen-Bereich wird nach dem Laden einmal zurückgesetzt
  var bereichZurueckgesetzt = false;

  // Offene Unterlagen beim Öffnen des Formulars im Status "Nachreichen" (Ausgangsbasis für selAnlage)
  var offeneBasis = [];

  /* ======================================================================
   * Hilfsfunktionen
   * ==================================================================== */
  function warnung(text) {
    if (window.console) console.warn('[Wirtschaftsplan p3] ' + text);
  }

  function warte(ms) {
    var d = $.Deferred();
    setTimeout(d.resolve, ms);
    return d.promise();
  }

  function abgelehnt(grund) {
    return $.Deferred().reject(grund).promise();
  }

  // [+] Ungültige Zeichen für Windows/Unix aus einem Dateinamen entfernen
  function sichereDateiName(name) {
    return $.trim(String(name).replace(/[\\/:*?"<>|\u0000-\u001f]+/g, '_'));
  }

  /* ======================================================================
   * Formularelemente und Variablen finden
   * ==================================================================== */

  // Trifft das Original und alle Kopien einer Wiederholung
  function feldSelektor(name) {
    return '[data-name="' + name + '"],[data-org-name="' + name + '"],[name="' + name + '"]';
  }

  function suche(name) {
    return $('.xm-form').find(feldSelektor(name));
  }

  // Eingabeelemente eines Feldes (das Feld selbst oder darin enthaltene)
  function eingaben($feld) {
    return $feld.filter('select,input').add($feld.find('select,input'));
  }

  function containerVon($feld) {
    return typeof $feld.getContainer === 'function' ? $feld.getContainer() : $feld.parent();
  }

  function gewaehlteGemeinde() {
    return eingaben(suche(CFG.gemeinde)).first().val() || '';
  }

  // Variable = verstecktes Eingabefeld, Zugriff über den Namen
  function variable(name) {
    return suche(name).first();
  }

  // Wert setzen; mit ereignisse = true zusätzlich input/change auslösen,
  // damit FORMCYCLE darauf reagiert (z. B. "Element wdh.")
  function setzeVariable(name, wert, ereignisse) {
    var $var = variable(name);
    if (!$var.length) {
      warnung('Variable "' + name + '" nicht gefunden – im Variablen-Bereich anlegen ' +
              '(nicht "Nur Server").');
      return;
    }
    if (String($var.val()) === String(wert)) return;

    $var.val(wert);
    if (ereignisse) {
      $var.get(0).dispatchEvent(new Event('input', { bubbles: true }));
      $var.get(0).dispatchEvent(new Event('change', { bubbles: true }));
    }
  }

  // Element, auf dem FORMCYCLE die Wiederholung verwaltet (Original, sonst erste Kopie)
  function wiederholbarerContainer() {
    var $form = $('.xm-form');
    var $original = $form.find('[data-name="' + CFG.container + '"]').first();
    return $original.length
      ? $original
      : $form.find('[data-org-name="' + CFG.container + '"]').first();
  }

  // Alle Wiederholungen in Dokumentreihenfolge.
  // Je nach FORMCYCLE-Version ist entweder der Container selbst die wiederholte
  // Einheit (Kopien sind .dynamic-row) oder die .dynamic-row sind Kinder des
  // Containers (der wiederholte Container-Inhalt).
  function wiederholungen() {
    var $treffer = suche(CFG.container);

    var $klone = $treffer.closest('.dynamic-row');
    if ($klone.length) return $klone;

    var $container = wiederholbarerContainer();
    if ($container.length) {
      var $zeilenImContainer = $container.find('.dynamic-row');
      if ($zeilenImContainer.length) return $zeilenImContainer;
      return $container;
    }

    return $treffer;
  }

  /* ======================================================================
   * Datenquelle laden
   * ==================================================================== */

  // CSV-Zeilen → { Gemeinde: [Eigenbetrieb, …] } (ohne Leerwerte und Dubletten)
  function gruppiereNachGemeinde(zeilen) {
    var ergebnis = {};
    $.each(zeilen, function (_, zeile) {
      var gemeinde = String(zeile[CFG.spalteGemeinde] || '');
      var betrieb = String(zeile[CFG.spalteEigenbetrieb] || '');
      if (!gemeinde) return;

      ergebnis[gemeinde] = ergebnis[gemeinde] || [];
      if (betrieb && ergebnis[gemeinde].indexOf(betrieb) < 0) {
        ergebnis[gemeinde].push(betrieb);
      }
    });
    return ergebnis;
  }

  // Ein Ladeversuch: Anfrage senden, Antwort prüfen und umformen
  function ladeEinmal() {
    return $.ajax({
      url: XFC_METADATA.urls.datasource_csv,
      dataType: 'json',
      data: { name: CFG.datenquelle, frid: XFC_METADATA.currentSessionFRID }
    }).then(function (antwort) {
      var gueltig = antwort && antwort.success !== false && Array.isArray(antwort.returnValue);
      return gueltig ? gruppiereNachGemeinde(antwort.returnValue) : abgelehnt(antwort);
    });
  }

  // Mit Wiederholung bei Fehlern (Netz, ungültige Antwort)
  function ladeDaten(versuch) {
    versuch = versuch || 1;
    return ladeEinmal().then(null, function (fehler) {
      if (versuch >= CFG.ladeVersucheMax) {
        if (window.console) console.error('[Wirtschaftsplan p3] Laden fehlgeschlagen', fehler);
        return abgelehnt(fehler);
      }
      return warte(CFG.ladeWartezeitMs).then(function () {
        return ladeDaten(versuch + 1);
      });
    });
  }

  function zeigeLadefehler() {
    var $container = containerVon(suche(CFG.gemeinde).first());
    if ($container.find('.wp-ladefehler').length) return;

    $('<div class="xm-error-text wp-ladefehler" role="alert"></div>')
      .text(CFG.fehlerText)
      .appendTo($container);
  }

  /* ======================================================================
   * Anzeige der Wiederholungen
   * ==================================================================== */

  function zeigeContainer(sichtbar) {
    wiederholbarerContainer().visible(sichtbar);
  }

  // Pflichtfeld-Stern, den FORMCYCLE im Label ablegt – darf beim Umbenennen nicht gelöscht werden
  function istSternKnoten(knoten, element) {
    return $.trim(knoten.nodeValue) === '*' ||
           $(knoten.parentNode).closest('[class*="star"],[class*="required"]', element).length > 0;
  }

  // Ersten Textknoten ersetzen – Formatierung aus dem Designer (fett, Farbe, …) und der
  // Pflichtfeld-Stern bleiben erhalten
  function setzeTitelText(element, text) {
    var walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT, null);
    var knoten;
    var gesetzt = false;

    while ((knoten = walker.nextNode())) {
      var leer = !$.trim(knoten.nodeValue.replace(/\u00a0/g, ' '));
      if (leer || istSternKnoten(knoten, element)) continue;

      knoten.nodeValue = gesetzt ? '' : text;
      gesetzt = true;
    }
    if (!gesetzt) element.appendChild(document.createTextNode(text));
  }

  // Wiederholung i bekommt den Titel "Wirtschaftsplan <Eigenbetrieb i>"
  function beschrifte(eigenbetriebe) {
    wiederholungen().each(function (index) {
      var betrieb = eigenbetriebe[index];
      if (betrieb === undefined) return;

      var $feld = $(this).find(feldSelektor(CFG.wirtschaftsplanFeld)).first();
      var label = $feld.length ? $($feld.getLabel().get(0)).get(0) : null;
      if (label) setzeTitelText(label, CFG.titelPraefix + betrieb);
    });
  }

  function leereWiederholung($zeile) {
    $zeile.find('input,textarea,select').each(function () {
      var $feld = $(this);
      if (typeof $feld.clear === 'function') {
        $feld.clear(); // FORMCYCLE-API
      } else if ($feld.is(':checkbox,:radio')) {
        $feld.prop('checked', false);
      } else if (!$feld.is(':button,:submit')) {
        $feld.val('');
      }
    });
  }

  /* ======================================================================
   * [+] Upload-Dateinamen
   *   divEigenbetriebeUploadbereich : "Haushalt <Gemeinde> <Haushaltsjahr> Eigenbetrieb <Eigenbetrieb>"
   *   divUnterlagenNachreichen     : "Haushalt <Gemeinde> <Haushaltsjahr> Nachreichung <selAnlage-Text>"
   * ==================================================================== */

  // Eigenbetrieb der Wiederholung (Label des Wirtschaftsplan-Feldes, sonst Position)
  function eigenbetriebFuerZeile($zeile) {
    if (!$zeile.length) return '';

    var $wp = $zeile.find(feldSelektor(CFG.wirtschaftsplanFeld)).first();
    if ($wp.length && typeof $wp.getLabel === 'function') {
      var labelEl = $wp.getLabel().get(0);
      if (labelEl) {
        var text = $.trim($(labelEl).text()).replace(/\s*\*$/, '');
        if (text.indexOf(CFG.titelPraefix) === 0) {
          return $.trim(text.slice(CFG.titelPraefix.length));
        }
      }
    }

    if (datenquelleGemeinde !== null) {
      var eigenbetriebe = eigenbetriebeDerGemeinde();
      var index = wiederholungen().index($zeile);
      if (index >= 0 && eigenbetriebe[index]) return eigenbetriebe[index];
    }
    return '';
  }

  // Gewählte Anlage der Zeile (per Zeile, sonst die erste im Formular)
  function anlageTextFuerZeile($zeile) {
    var $auswahl = eingaben($zeile.find(feldSelektor(CFG.anlage))).filter('select').first();
    if (!$auswahl.length) $auswahl = anlageAuswahlen().first();
    return $auswahl.length ? $.trim($auswahl.find('option:selected').text()) : '';
  }

  // Wert der Formularvariable "Haushaltsjahr" (leer, wenn nicht vorhanden)
  function haushaltsjahrWert() {
    var $jahr = variable(CFG.haushaltsjahrVariable);
    return $jahr.length ? $.trim($jahr.val() || '') : '';
  }

  // Nicht-leere Teile mit Leerzeichen verbinden
  function nameAusTeilen(teile) {
    var echt = [];
    for (var i = 0; i < teile.length; i++) {
      if (teile[i]) echt.push(teile[i]);
    }
    return echt.join(' ');
  }

  // divEigenbetriebeUploadbereich: "Haushalt <Gemeinde> <Haushaltsjahr> Eigenbetrieb <Eigenbetrieb>"
  function dateiNameEigenbetriebe(input) {
    if (datenquelleGemeinde === null) return '';

    var $zeile = $(input).closest('.dynamic-row');
    var gemeinde = gewaehlteGemeinde();
    var betrieb = eigenbetriebFuerZeile($zeile);
    var jahr = haushaltsjahrWert();

    var teile = ['Haushalt', gemeinde, jahr];
    if (betrieb) { teile.push('Eigenbetrieb'); teile.push(betrieb); }

    var name = nameAusTeilen(teile);
    return name === 'Haushalt' ? '' : name;
  }

  // divUnterlagenNachreichen / Feld uplNeueAnlage: "Haushalt <Gemeinde> <Haushaltsjahr> Nachreichung <selAnlage>"
  function dateiNameNachreichen(input) {
    var $zeile = $(input).closest('.dynamic-row');
    var gemeinde = gewaehlteGemeinde();
    var jahr = haushaltsjahrWert();
    var anlage = anlageTextFuerZeile($zeile);

    var teile = ['Haushalt', gemeinde, jahr];
    if (anlage) { teile.push('Nachreichung'); teile.push(anlage); }

    var name = nameAusTeilen(teile);
    return name === 'Haushalt' ? '' : name;
  }

  // Ersetzt die gewählten Dateien durch Kopien mit dem übergebenen Basisnamen.
  // Eindeutiger Name + eindeutiger Zeitstempel → jede Auswahl ist eine eigene Datei.
  function benenneUploads(input, basis) {
    if (!input || input.type !== 'file') return;
    if (!input.files || !input.files.length) return;
    if (typeof DataTransfer === 'undefined') return;
    if (!basis) return;

    var transfer = new DataTransfer();
    var zaehler = {};
    var stempel = Date.now();

    for (var i = 0; i < input.files.length; i++) {
      var datei = input.files[i];
      var endung = (datei.name.match(/\.[^.]+$/) || [''])[0];
      var nummer = (zaehler[basis] || 0) + 1;
      zaehler[basis] = nummer;

      var nameOhneEndung = nummer > 1 ? basis + CFG.dateiNameTrenner + nummer : basis;
      var name = sichereDateiName(nameOhneEndung + endung);

      transfer.items.add(new File([datei], name, {
        type: datei.type,
        lastModified: stempel + i   // eindeutig pro Datei
      }));
    }

    try {
      input.files = transfer.files;
    } catch (e) {
      warnung('Dateiname konnte nicht gesetzt werden: ' + e);
    }
  }

  /* ======================================================================
   * [+] Validierung
   * ==================================================================== */

  /* ----------------------------------------------------------------------
   * 1) Wirtschaftsplan je Eigenbetrieb: Datei vs. "Nachreichen"
   * -------------------------------------------------------------------- */

  // Datei-Eingaben eines Upload-Feldes (Feld selbst oder darin enthalten)
  function dateiEingaben($feld) {
    return $feld.filter('input[type="file"]').add($feld.find('input[type="file"]'));
  }

  // true, sobald in dem Upload-Feld eine Datei ausgewählt bzw. hinterlegt ist
  function hatDatei($feld) {
    var gefunden = false;

    dateiEingaben($feld).each(function () {
      var $input = $(this);

      if (this.files && this.files.length > 0) {
        gefunden = true;
        return;
      }

      // Ajax-Upload (falls im Designer aktiviert)
      if ($input.hasClass('ajax-upload') && $.xutil && $.xutil.ajaxUploadManager &&
          typeof $.xutil.ajaxUploadManager.getUpload === 'function') {
        var upload = $.xutil.ajaxUploadManager.getUpload($input);
        if (upload && upload.state !== 'failure') {
          gefunden = true;
          return;
        }
      }

      // Fallback, wenn der Browser keine FileList liefert
      if (!this.files && $input.val()) gefunden = true;
    });

    return gefunden;
  }

  // Zeile (dynamic-row) eines Feldes; bei nicht wiederholten Bereichen der Container
  function zeileVon($el) {
    $el = $($el).first();
    if (!$el.length) return $();

    var $zeile = $el.closest('.dynamic-row');
    if ($zeile.length) return $zeile;

    var $bereich = $el.closest(feldSelektor(CFG.container));
    if ($bereich.length) return $bereich;

    $bereich = $el.closest(feldSelektor(CFG.nachreichenContainer));
    if ($bereich.length) return $bereich;

    return $el.parent();
  }

  function radiosVon($feld) {
    return $feld.filter('input[type="radio"]').add($feld.find('input[type="radio"]'));
  }

  function gewaehlterWirtschaftsplan($wahl) {
    return radiosVon($wahl).filter(':checked').val() || '';
  }

  // Fehlertext, wenn eine Datei hinterlegt ist, obwohl "Nachreichen" gewählt ist
  function wirtschaftsplanKonfliktText($wahl, $upload) {
    if (gewaehlterWirtschaftsplan($wahl) !== CFG.nachreichenWert) return '';
    return hatDatei($upload) ? CFG.konfliktText : '';
  }

  // FORMCYCLE legt errorFunc am .XItem-Feld ab, bei Radio-/Upload-Feldern ist das
  // ggf. ein Wrapper um die eigentlichen Inputs.
  function feldElement($input) {
    var $feld = $input.closest('.XItem');
    return $feld.length ? $feld : $input;
  }

  // Beide ansprechen: den inneren Input und das eigentliche .XItem-Feld
  function feldZiele($input) {
    return $input.add(feldElement($input));
  }

  // Registriert die Prüfung für eine Wiederholung (Radio + Upload derselben Zeile)
  function registriereWirtschaftsplanZeile($zeile) {
    if (!$zeile || !$zeile.length) return;

    var $wahl = $zeile.find(feldSelektor(CFG.wirtschaftsplanFeld));
    var $upload = $zeile.find(feldSelektor(CFG.uploadFeld));
    if (!$wahl.length || !$upload.length) return;

    var $wahlZiel = feldZiele($wahl);
    var $uploadZiel = feldZiele($upload);

    // errorFunc einmalig je Feld; die Prüfung läuft bei jeder Validierung mit
    if (!$wahlZiel.data('wpWirtschaftsplanValidator')) {
      $wahlZiel.data('wpWirtschaftsplanValidator', true);
      $wahlZiel.errorFunc(function () {
        return wirtschaftsplanKonfliktText($wahl, $upload);
      });
    }

    if (!$uploadZiel.data('wpWirtschaftsplanValidator')) {
      $uploadZiel.data('wpWirtschaftsplanValidator', true);
      $uploadZiel.errorFunc(function () {
        return wirtschaftsplanKonfliktText($wahl, $upload);
      });
    }
  }

  // Zeile sofort prüfen und Meldungen an beiden Feldern anzeigen/entfernen
  function validiereWirtschaftsplanZeile($zeile) {
    if (!$zeile || !$zeile.length) return;

    var $wahl = $zeile.find(feldSelektor(CFG.wirtschaftsplanFeld));
    var $upload = $zeile.find(feldSelektor(CFG.uploadFeld));

    if ($wahl.length) feldElement($wahl).validate();
    if ($upload.length) feldElement($upload).validate();
  }

  // Beim Öffnen eines gespeicherten Formulars bestehende Konflikte sofort anzeigen
  function zeigeBestehendeWirtschaftsplanKonflikte() {
    wiederholungen().each(function () {
      var $zeile = $(this);
      var $wahl = $zeile.find(feldSelektor(CFG.wirtschaftsplanFeld));
      var $upload = $zeile.find(feldSelektor(CFG.uploadFeld));

      if ($wahl.length && $upload.length &&
          wirtschaftsplanKonfliktText($wahl, $upload)) {
        validiereWirtschaftsplanZeile($zeile);
      }
    });
  }

  /* ----------------------------------------------------------------------
   * 2) selAnlage: doppelte Auswahl über die Wiederholungen hinweg
   * -------------------------------------------------------------------- */

  function anlageWert($select) {
    return $.trim($select.val() || '');
  }

  function anlageSichtbar($select) {
    return $select.is(':visible');
  }

  // Fehlertext, wenn dieselbe Anlage in mehr als einer sichtbaren Zeile gewählt ist
  function anlageDubletteText($select) {
    var wert = anlageWert($select);
    if (!wert) return '';
    if (CFG.dublettenErlaubt.indexOf(wert) >= 0) return '';
    if (!anlageSichtbar($select)) return '';

    var anzahl = 0;
    anlageAuswahlen().each(function () {
      var $andere = $(this);
      if (anlageSichtbar($andere) && anlageWert($andere) === wert) anzahl++;
    });

    return anzahl > 1 ? CFG.dubletteText : '';
  }

  function registriereAnlageValidator($select) {
    if (!$select.length) return;

    var $ziel = feldZiele($select);
    if ($ziel.data('wpDublettenValidator')) return;

    $ziel.data('wpDublettenValidator', true);
    $ziel.errorFunc(function () {
      var text = anlageDubletteText($select);
      // merken, damit die Meldung später gezielt wieder entfernt werden kann
      $select.data('wpDubletteAktiv', text !== '');
      return text;
    });
  }

  // Hat das Feld aktuell einen angezeigten Fehler? Nicht nur unser eigenes Flag prüfen:
  // FORMCYCLE setzt data-error am Feld, die Klasse "error" am Wiederholungscontainer
  // und schreibt die Meldung in .xm-error-text.
  function anlageZeileHatFehler($select) {
    if ($select.data('wpDubletteAktiv')) return true;

    var fehler = $select.attr('data-error');
    if (fehler !== undefined && fehler !== null && fehler !== '') return true;

    if (typeof $select.getContainer === 'function') {
      var $zeile = $select.getContainer(true);
      if ($zeile && $zeile.length) {
        if ($zeile.hasClass('error')) return true;
        if ($zeile.find('.xm-error-text').text().indexOf(CFG.dubletteText) >= 0) return true;
      }
    }
    return false;
  }

  // Fehler sofort anzeigen bzw. nach dem Löschen einer Zeile wieder entfernen
  function pruefeAnlageDubletten() {
    anlageAuswahlen().each(function () {
      var $select = $(this);
      registriereAnlageValidator($select);

      var text = anlageDubletteText($select);
      if (text) {
        $select.data('wpDubletteAktiv', true);
        // Der errorFunc-Validator liefert den Text; validate() zeigt ihn sofort an
        feldZiele($select).validate();
      } else if (anlageZeileHatFehler($select)) {
        // Auswahl ist jetzt eindeutig bzw. die doppelte Zeile wurde entfernt:
        // alten Fehler entfernen und das Feld neu validieren (ggf. Pflichtprüfung)
        $select.data('wpDubletteAktiv', false);
        $select.setError();
        feldZiele($select).validate();
      }
    });
  }

  /* ----------------------------------------------------------------------
   * Registrierung und Beobachtung der Wiederholungen
   * -------------------------------------------------------------------- */

  // $bereich: ganzes Formular, ein Container oder eine neue Wiederholung
  function registriereValidierungen($bereich) {
    $bereich = $bereich && $bereich.length ? $bereich : $('.xm-form');

    var $zeilen;
    if ($bereich.hasClass('dynamic-row')) {
      $zeilen = $bereich;
    } else if ($bereich.is('.xm-form')) {
      $zeilen = wiederholungen();
    } else {
      var $container = $bereich.is(feldSelektor(CFG.container))
        ? $bereich
        : $bereich.find(feldSelektor(CFG.container)).first();
      $zeilen = $container.length
        ? $container.find('.dynamic-row')
        : $bereich.find('.dynamic-row');
      if (!$zeilen.length && $container.length) $zeilen = $container;
    }

    $zeilen.each(function () {
      registriereWirtschaftsplanZeile($(this));
    });

    var $anlagen = $bereich.find(feldSelektor(CFG.anlage)).filter('select');
    if ($bereich.is('select') && $bereich.is(feldSelektor(CFG.anlage))) {
      $anlagen = $anlagen.add($bereich);
    }
    $anlagen.each(function () {
      registriereAnlageValidator($(this));
    });
  }

  // Fallback, falls eine Zeile ohne delRow-Ereignis entfernt wird.
  // Reagiert nur, wenn sich die Anzahl der selAnlage-Felder ändert.
  function beobachteAnlageZeilen() {
    if (typeof MutationObserver === 'undefined') return;

    var form = $('.xm-form').get(0);
    if (!form) return;

    var letzteAnzahl = anlageAuswahlen().length;
    var timer = null;

    new MutationObserver(function () {
      if (timer) return;

      timer = setTimeout(function () {
        timer = null;
        var anzahl = anlageAuswahlen().length;
        if (anzahl === letzteAnzahl) return;

        letzteAnzahl = anzahl;
        registriereValidierungen($('.xm-form'));
        pruefeAnlageDubletten();
      }, 100);
    }).observe(form, { childList: true, subtree: true });
  }

  /* ======================================================================
   * Anzahl der Wiederholungen steuern
   * ==================================================================== */

  // Anzahl in die Variable schreiben → FORMCYCLE passt die Wiederholungen an ("Element wdh.")
  function schreibeAnzahl(n) {
    setzeVariable(CFG.anzahlVariable, n, true);
  }

  // Aktuelle Anzahl Wiederholungen oder null, wenn der Container nicht wiederholbar ist
  function aktuelleAnzahl($container) {
    if (!$container.length) return null;
    try {
      var anzahl = $container.dynamic('getRowSize');
      return typeof anzahl === 'number' && !isNaN(anzahl) ? anzahl : null;
    } catch (e) {
      return null;
    }
  }

  // Auf eine Wiederholung zurück, Inhalt der ersten leeren
  // (Hochgeladene Dateien gehören zur alten Gemeinde)
  function setzeWiederholungenZurueck($container) {
    schreibeAnzahl(1);
    $container.dynamic('setRowSize', 1);
    leereWiederholung(wiederholungen().first());
  }

  function stelleAnzahlEin($container, n) {
    schreibeAnzahl(n);
    // Absicherung, falls "Element wdh." im Designer nicht gesetzt ist
    if ($container.dynamic('getRowSize') !== n) $container.dynamic('setRowSize', n);

    if ($container.dynamic('getRowSize') < n) {
      warnung('Maximale Anzahl Wiederholungen zu klein für ' + n);
    }
  }

  /* ======================================================================
   * Anlage-Auswahl: Wirtschaftsplan je Eigenbetrieb
   * ==================================================================== */

  // Texte der Eigenbetriebe, bei denen im Wirtschaftsplan "Nachreichen" gewählt ist
  // (Radio-Auswahl: die gewählte Option ist :checked)
  function eigenbetriebeZumNachreichen(eigenbetriebe) {
    var texte = [];
    wiederholungen().each(function (index) {
      var betrieb = eigenbetriebe[index];
      var wahl = $(this).find('input[type="radio"]:checked').val();
      if (betrieb !== undefined && wahl === CFG.nachreichenWert) {
        texte.push(CFG.titelPraefix + betrieb);
      }
    });
    return texte;
  }

  function eigenbetriebeDerGemeinde() {
    var gemeinde = gewaehlteGemeinde();
    return (gemeinde && datenquelleGemeinde[gemeinde]) || [];
  }

  function liesGemerkteListe() {
    var wert = $.trim(variable(CFG.offenListe).val() || '');
    if (!wert) return [];
    return $.grep($.map(wert.split(CFG.listenTrenner), $.trim), function (text) { return text !== ''; });
  }

  function istWirtschaftsplan(text) {
    return text.indexOf(CFG.titelPraefix) === 0;
  }

  /* ======================================================================
   * Offene Liste (tfOffenListe)
   * ==================================================================== */

  // Wirtschaftspläne und Checklistenpunkte mit "Nachreichen" (Reihenfolge wie im Formular)
  function ermittleOffeneListe(eigenbetriebe) {
    var liste = eigenbetriebe ? eigenbetriebeZumNachreichen(eigenbetriebe) : [];
    $.each(CFG.checkliste, function (_, eintrag) {
      var $eingaben = eingaben(suche(eintrag.feld));
      var wahl = $eingaben.filter(':radio:checked').val() || $eingaben.filter('select').val();
      if (wahl === CFG.nachreichenWert) liste.push(eintrag.text);
    });
    return liste;
  }

  // Beim Ausfüllen: Liste aus der Checkliste berechnen und in der Variable speichern
  function schreibeOffenListe(eigenbetriebe) {
    if (eigenbetriebe === undefined && datenquelleGemeinde !== null) {
      eigenbetriebe = eigenbetriebeDerGemeinde();
    }
    setzeVariable(CFG.offenListe, ermittleOffeneListe(eigenbetriebe).join(CFG.listenTrenner));
  }

  // Beim Klick auf "Formular aktualisieren": Aus den gewählten Anlagen entsteht
  //  - tfOffenListe   = Ausgangsliste abzüglich der gewählten Anlagen
  //  - tfNachgereicht = die gewählten Anlagen (auch "Sonstiges"), für die Mails
  function beimAktualisieren() {
    var gewaehlt = [];
    anlageAuswahlen().each(function () {
      if (!$(this).val()) return;
      var text = $.trim($(this).find('option:selected').text());
      if (gewaehlt.indexOf(text) < 0) gewaehlt.push(text);
    });
    var rest = $.grep(offeneBasis, function (text) { return gewaehlt.indexOf(text) < 0; });
    setzeVariable(CFG.offenListe, rest.join(CFG.listenTrenner));
    setzeVariable(CFG.nachgereichtVariable, gewaehlt.join(CFG.listenTrenner));
  }

  // Führt die Funktion beim Klick auf den Button aus. Capture-Phase: läuft vor dem
  // Absenden-Handler von FORMCYCLE, die Variable ist also schon gesetzt, wenn das Formular
  // abgeschickt wird (Enter in einem Feld löst ebenfalls einen Klick auf den Button aus).
  function beiKlickAuf(buttonName, funktion) {
    var formElement = $('.xm-form').get(0);
    if (!formElement) return;
    formElement.addEventListener('click', function (ereignis) {
      if ($(ereignis.target).closest(feldSelektor(buttonName)).length) funktion();
    }, true);
  }

  // Schreibt Namen und Status der Eigenbetriebe in Variablen, damit sie
  // in den Formulardaten und damit in der E-Mail des Workflows erscheinen
  function schreibeEigenbetriebeVariablen(eigenbetriebe) {
    var status = [];
    wiederholungen().each(function (index) {
      var betrieb = eigenbetriebe[index];
      if (betrieb === undefined) return;
      var wahl = $(this).find('input[type="radio"]:checked').val() || '';
      status.push(betrieb + ': ' + wahl);
    });
    setzeVariable(CFG.eigenbetriebeListeVariable,
                  eigenbetriebe.length ? eigenbetriebe.join(', ') : CFG.keineText);
    setzeVariable(CFG.statusVariable,
                  status.length ? status.join(', ') : CFG.keineText);
  }

  // Ermittelt die Eigenbetriebe mit "Nachreichen" und aktualisiert Auswahl und Status-Variablen.
  // (tfOffenListe wird erst beim Klick auf btnAbsenden geschrieben.)
  function merkeNachreichen(eigenbetriebe) {
    anlageTexte = eigenbetriebeZumNachreichen(eigenbetriebe);
    aktualisiereAnlageAuswahl($('.xm-form'));
    schreibeEigenbetriebeVariablen(eigenbetriebe);
  }

  function istEigenbetriebOption(option) {
    return option.value === CFG.anlageOption || $(option).hasClass('wp-eigenbetrieb');
  }

  // Ersetzt in einer selAnlage-Auswahl die Eigenbetrieb-Optionen durch die aktuelle Liste
  function setzeAnlageOptionen($auswahl, texte) {
    var $alt = $auswahl.find('option').filter(function () { return istEigenbetriebOption(this); });
    if (!$alt.length) return;

    var gewaehlt = $auswahl.val();
    $.each(texte, function (_, text) {
      $('<option class="wp-eigenbetrieb"></option>').val(text).text(text).insertBefore($alt.first());
    });
    $alt.remove();

    $auswahl.val(gewaehlt);
    if ($auswahl.val() === null) $auswahl.val('');
  }

  // Im Status "Nachreichen" bleiben nur Punkte, die noch offen sind ("Sonstiges" gehört nicht
  // zur Liste und bleibt immer wählbar)
  function entferneNichtOffeneOptionen($auswahl) {
    var checklisteTexte = $.map(CFG.checkliste, function (eintrag) { return eintrag.text; });
    $auswahl.find('option').each(function () {
      var text = $.trim($(this).text());
      var gehoertZurListe = checklisteTexte.indexOf(text) >= 0 || CFG.workflowEintraege.indexOf(text) >= 0;
      if (gehoertZurListe && offeneBasis.indexOf(text) < 0) $(this).remove();
    });
  }

  // $bereich: ganzes Formular oder eine neu hinzugefügte Wiederholung
  function aktualisiereAnlageAuswahl($bereich) {
    // Eigenbetriebe: beim Nachreichen aus der offenen Liste, sonst aus der Checkliste
    var texte = nachreichenStatus ? $.grep(offeneBasis, istWirtschaftsplan) : anlageTexte;
    if (texte === null) return; // Eigenbetriebe noch nicht ermittelt

    eingaben($bereich.find(feldSelektor(CFG.anlage))).filter('select').each(function () {
      setzeAnlageOptionen($(this), texte);
      if (nachreichenStatus) entferneNichtOffeneOptionen($(this));
    });
  }

  /* ======================================================================
   * Nachreichen: Jede Nachreichung beginnt mit einem leeren Bereich
   * ==================================================================== */

  function nachreichenContainerElement() {
    var $form = $('.xm-form');
    var $original = $form.find('[data-name="' + CFG.nachreichenContainer + '"]').first();
    return $original.length
      ? $original
      : $form.find('[data-org-name="' + CFG.nachreichenContainer + '"]').first();
  }

  function anlageAuswahlen() {
    return eingaben(suche(CFG.anlage)).filter('select');
  }

  // Eine Zeile ohne Datei und Auswahl; bereits Nachgereichtes steht nicht mehr im Formular
  function setzeNachreichenBereichZurueck() {
    var $container = nachreichenContainerElement();
    if (!$container.length) return;
    try {
      if (aktuelleAnzahl($container) > 1) $container.dynamic('setRowSize', 1);
      leereWiederholung($container.find('.dynamic-row').first());
    } catch (e) {
      warnung('Nachreichen-Bereich konnte nicht zurückgesetzt werden: ' + e);
    }
  }

  /* ======================================================================
   * Hauptlogik
   * ==================================================================== */

  // zuruecksetzen = true: vom Nutzer ausgelöster Gemeindewechsel → alte Zeilen verwerfen
  function aktualisiere(zuruecksetzen) {
    if (datenquelleGemeinde === null) return; // Daten noch nicht geladen

    var eigenbetriebe = eigenbetriebeDerGemeinde();
    var $container = wiederholbarerContainer();
    var anzahlJetzt = aktuelleAnzahl($container);

    if (anzahlJetzt === null) {
      warnung('"' + CFG.container + '" ist nicht wiederholbar – ' +
              'im Designer bei diesem Container "Wiederholen" aktivieren.');
      zeigeContainer(true);
      return;
    }

    if (zuruecksetzen) setzeWiederholungenZurueck($container);

    // Mindestens eine Wiederholung; bei 0 Eigenbetrieben wird der Container ausgeblendet
    stelleAnzahlEin($container, Math.max(eigenbetriebe.length, 1));
    zeigeContainer(eigenbetriebe.length > 0);

    beschrifte(eigenbetriebe);

    merkeNachreichen(eigenbetriebe);
  }

  /* ======================================================================
   * Start
   * ==================================================================== */

  $(function () {
    // [+] Upload-Dateien beim Auswählen umbenennen.
    // Capture-Phase (true): läuft vor dem change-Handler von FORMCYCLE, sodass dieser bereits
    // die umbenannte Dateiliste sieht. `input.files = …` löst kein weiteres change aus.
    document.addEventListener('change', function (ereignis) {
      var input = ereignis.target;
      if (!input || input.type !== 'file') return;

      // divEigenbetriebeUploadbereich: "Haushalt <Gemeinde> <Jahr> Eigenbetrieb <Eigenbetrieb>"
      if ($(input).closest(feldSelektor(CFG.container)).length) {
        benenneUploads(input, dateiNameEigenbetriebe(input));
        return;
      }

      // divUnterlagenNachreichen / Feld uplNeueAnlage: "Haushalt <Gemeinde> <Jahr> Nachreichung <Anlage>"
      /*if ($(input).closest(feldSelektor(CFG.nachreichenUploadFeld)).length ||
          $(input).closest(feldSelektor(CFG.nachreichenContainer)).length) {
        benenneUploads(input, dateiNameNachreichen(input));
      }*/
    }, true);

    // [+] Doppelte Anlage: Änderung an einer selAnlage-Auswahl prüft alle Zeilen neu
    $('.xm-form').on('change', 'select', function () {
      if ($(this).is(feldSelektor(CFG.anlage))) pruefeAnlageDubletten();
    });

    // [+] Wirtschaftsplan: Datei geändert (Auswahl oder Entfernen) → Zeile neu prüfen
    $('.xm-form').on('change', feldSelektor(CFG.uploadFeld), function () {
      var $zeile = zeileVon(this);
      if (!$zeile.length) return;
      setTimeout(function () {
        validiereWirtschaftsplanZeile($zeile);
      }, 0);
    });

    // [+] Datei über die FORMCYCLE-Oberfläche entfernt (clear) → Zeile neu prüfen
    $('.xm-form').on('xm-file-changed', function (_, daten) {
      var id = daten && daten.id;
      if (!id) return;
      var el = document.getElementById(id);
      if (!el || !$(el).is(feldSelektor(CFG.uploadFeld))) return;

      var $zeile = zeileVon(el);
      setTimeout(function () {
        validiereWirtschaftsplanZeile($zeile);
      }, 0);
    });

    // [+] Zeile entfernt: verbleibende selAnlage-Dubletten neu bewerten,
    // damit die Fehlermeldung bei den übrigen Feldern verschwindet
    $('.xm-form').on('delRow removeRow', function () {
      pruefeAnlageDubletten();
    });

    // [+] Neuere FORMCYCLE-API (ab 8.1) zusätzlich abonnieren, falls die
    // jQuery-Ereignisse in einer künftigen Version entfallen
    if ($.xutil && typeof $.xutil.on === 'function') {
      $.xutil.on('deleteRow', function () {
        pruefeAnlageDubletten();
      });

      $.xutil.on('fileChange', function (daten) {
        var id = daten && daten.id;
        if (!id) return;
        var el = document.getElementById(id);
        if (!el || !$(el).is(feldSelektor(CFG.uploadFeld))) return;

        var $zeile = zeileVon(el);
        setTimeout(function () {
          validiereWirtschaftsplanZeile($zeile);
        }, 0);
      });
    }

    // Neue Wiederholung (Eigenbetrieb oder weitere Anlage) oder fertig geladenes Formular:
    // Eigenbetriebe beschriften, feste Option in selAnlage ersetzen, Validierung registrieren
    $('.xm-form').on('ready addRow', function (_, daten) {
      var neueZeile = daten && daten.container;
      var $bereich = neueZeile ? $(neueZeile) : $('.xm-form');

      // Fertig geladenes Formular: gespeicherte Zeilen noch einmal zurücksetzen (einmalig),
      // falls FORMCYCLE sie erst nach dem Start des Skripts wiederhergestellt hat
      if (nachreichenStatus && !neueZeile && !bereichZurueckgesetzt) {
        bereichZurueckgesetzt = true;
        setzeNachreichenBereichZurueck();
      }

      if (datenquelleGemeinde !== null) beschrifte(eigenbetriebeDerGemeinde());
      aktualisiereAnlageAuswahl($bereich);

      // [+] Validierung für neue/alle Zeilen registrieren
      registriereValidierungen($bereich);
      if (!neueZeile) zeigeBestehendeWirtschaftsplanKonflikte();
      pruefeAnlageDubletten();
    });

    // [+] Validierung sofort für den aktuell gerenderten Stand registrieren
    registriereValidierungen($('.xm-form'));
    beobachteAnlageZeilen();

    // Status "Nachreichen": Die Checkliste ist nicht im Formular, nur die Anlage-Auswahl
    if (!suche(CFG.container).length) {
      nachreichenStatus = true;
      if (!variable(CFG.offenListe).length) {
        warnung('Variable "' + CFG.offenListe + '" nicht gefunden – Formular neu importieren ' +
                '(Variable anlegen, nicht "Nur Server").');
      }
      offeneBasis = liesGemerkteListe();
      setzeNachreichenBereichZurueck();
      aktualisiereAnlageAuswahl($('.xm-form'));
      pruefeAnlageDubletten();

      // Beim Aktualisieren: gewählte Anlagen aus der Liste entfernen, Nachgereichtes merken
      beiKlickAuf(CFG.aktualisierenButton, beimAktualisieren);
      return;
    }

    zeigeContainer(false);

    eingaben(suche(CFG.gemeinde)).on('change', function () {
      aktualisiere(true);
    });

    // "Vorhanden"/"Nachreichen" geändert: betroffene Zeile prüfen
    // (nur Radios im Container) und Eigenbetriebe neu merken
    $('.xm-form').on('change', 'input[type="radio"]', function () {
      var $zeile = zeileVon(this);
      if ($zeile.length && $zeile.find(feldSelektor(CFG.uploadFeld)).length) {
        validiereWirtschaftsplanZeile($zeile);
      }

      var imContainer = wiederholungen().has(this).length > 0;
      if (imContainer && datenquelleGemeinde !== null) merkeNachreichen(eigenbetriebeDerGemeinde());
    });

    // Beim Absenden ist die Checkliste final: offene Liste einmal berechnen
    beiKlickAuf(CFG.absendenButton, schreibeOffenListe);

    // Erster Aufbau ohne Zurücksetzen: beim Wiederöffnen bleiben Dateien erhalten
    ladeDaten().then(function (daten) {
      datenquelleGemeinde = daten;
      aktualisiere(false);
    }, zeigeLadefehler);
  });
})(jQuery);
