package com.dogukan.isler

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class TimeParserTest {
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0) // Monday

    private fun check(text: String, at: String?, title: String, from: LocalDateTime = now) {
        val result = TimeParser.parse(text, from)
        assertEquals("time of '$text'", at?.let(LocalDateTime::parse), result.at)
        assertEquals("title of '$text'", title, result.title)
    }

    @Test fun durations() {
        check("15 dk cansunun yanına git pcye bak", "2026-12-28T10:15", "Cansunun yanına git pcye bak")
        check("15dk sonra servera bak", "2026-12-28T10:15", "Servera bak")
        check("yarım saat sonra ara", "2026-12-28T10:30", "Ara")
        check("Bir buçuk saat sonra toplantı", "2026-12-28T11:30", "Toplantı")
        check("yedeği kontrol et 2 saat", "2026-12-28T12:00", "Yedeği kontrol et")
        check("1 saat 20 dk sonra çık", "2026-12-28T11:20", "Çık")
        check("3 gün sonra fatura kes", "2026-12-31T10:00", "Fatura kes")
        check("on beş dakika içinde dön", "2026-12-28T10:15", "Dön")
    }

    @Test fun dayParts() {
        check("merve hanımı ara öğlen", "2026-12-28T12:30", "Merve hanımı ara")
        check("Merve hanımı ara öğlen falan", "2026-12-28T12:30", "Merve hanımı ara")
        check("akşam 8'de yedek al", "2026-12-28T20:00", "Yedek al")
        check("öğleden sonra 3 toplantı", "2026-12-28T15:00", "Toplantı")
        check("yarın sabah disk değiştir", "2026-12-29T09:00", "Disk değiştir")
        check("sabah ara", "2026-12-29T09:00", "Ara")
    }

    @Test fun clockTimes() {
        check("14:30 toplantı", "2026-12-28T14:30", "Toplantı")
        check("saat 14.30'da toplantı", "2026-12-28T14:30", "Toplantı")
        check("3'te Ali'yi ara", "2026-12-28T15:00", "Ali'yi ara")
        check("saat üç buçukta çık", "2026-12-28T15:30", "Çık")
        check("9'da ara", "2026-12-28T21:00", "Ara")
        check("11'de ara", "2026-12-28T11:00", "Ara")
        check("13:00 yemek", "2026-12-29T13:00", "Yemek", LocalDateTime.of(2026, 12, 28, 14, 0))
    }

    @Test fun days() {
        check("yarın 9'da sunucu diski değiştir", "2026-12-29T09:00", "Sunucu diski değiştir")
        check("cuma günü ETA güncelle", "2027-01-01T09:00", "ETA güncelle")
        check("salı 14:00 ziyaret", "2026-12-29T14:00", "Ziyaret")
        check("haftaya salı ziyaret", "2027-01-05T09:00", "Ziyaret")
        check("pazartesi rapor", "2027-01-04T09:00", "Rapor")
        check("YARIN fatura", "2026-12-29T09:00", "Fatura")
    }

    @Test fun plainTextStaysUntouched() {
        for (text in listOf(
            "sunucu diskini değiştir", "192.168.1.10 ping at", "10.50 TL iade", "Salih'i ara", "ondan haber al",
            "2 disk al", "15 dk önce aradı", "bugün cansuya uğra", "SQL 2025 kur",
        )) check(text, null, text)
    }

    @Test fun keepsTextWhenNothingElseIsLeft() = check("15 dk", "2026-12-28T10:15", "15 dk")

    @Test fun relativeDaysKeepTheClockTime() {
        check("2 gün sonra 9'da disk değiştir", "2026-12-30T09:00", "Disk değiştir")
        check("iki gün sonra sabah ara", "2026-12-30T09:00", "Ara")
        check("1 hafta sonra 14:30 toplantı", "2027-01-04T14:30", "Toplantı")
    }

    @Test fun calendarDates() {
        check("15 ocak 14:00 toplantı", "2027-01-15T14:00", "Toplantı")
        check("30 Aralık'ta fatura kes", "2026-12-30T09:00", "Fatura kes")
        check("3 mart akşam 8'de yemek", "2027-03-03T20:00", "Yemek")
        check("31 şubat rapor", null, "31 şubat rapor")
    }

    @Test fun more() {
        check("yarın 3'te Ali", "2026-12-29T15:00", "Ali")
        check("5 dakika sonra yazıcıya bak", "2026-12-28T10:05", "Yazıcıya bak")
        check("akşam üstü ara", "2026-12-28T17:00", "Ara")
        check("saat 11'de servis", "2026-12-28T11:00", "Servis")
        check("gece 12'de yedek", "2026-12-29T00:00", "Yedek")
    }
}
