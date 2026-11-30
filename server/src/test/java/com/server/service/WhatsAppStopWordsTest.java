package com.server.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a customer's WhatsApp message asks (B-M2): no more bills (STOP and its kin, in English and
 * Hindi, checked first), bills again (only a whole START or "Send my bills"), or neither. The firm's
 * number also gets ordinary chats, so a bare "don't send" about goods, or "stop" in an address, is
 * neither.
 */
class WhatsAppStopWordsTest {

    @Test
    void stopAndItsKin_stopBills() {
        for (String text : new String[]{"STOP", "Stop.", "stop!!", "Please stop", "pls stop it", "stop sending", "Stop sending me these",
                "Unsubscribe", "opt out", "Stop WhatsApp bills", "Stop bills on WhatsApp", "please stop the whatsapp bills",
                "Don't send my bills", "Don’t send me bills on WhatsApp", "do not send whatsapp messages", "no more bills",
                "band", "band karo", "bills band kar do", "roko", "bill mat bhejo", "whatsapp bill nahi chahiye",
                "बंद", "बंद करो", "रोको", "बिल मत भेजो", "व्हाट्सएप बिल नहीं चाहिए"}) {
            assertThat(WhatsAppWebhookService.asksToStop(text)).as(text).isTrue();
            assertThat(WhatsAppWebhookService.asksToStart(text)).as(text).isFalse();
        }
    }

    @Test
    void startOrSendMyBills_startThemAgain() {
        for (String text : new String[]{"START", "Start.", "start bills", "please start again", "Send my bills", "send me my bills",
                "Send my bills please", "chalu karo", "शुरू करो", "resume"}) {
            assertThat(WhatsAppWebhookService.asksToStart(text)).as(text).isTrue();
            assertThat(WhatsAppWebhookService.asksToStop(text)).as(text).isFalse();
        }
    }

    @Test
    void ordinaryChats_changeNothing() {
        for (String text : new String[]{"Hello", "ok thanks", "bus stop ke paas wali dukan", "kal maal mat bhejo", "nahi chahiye",
                "send my bills and also 2 bags of rice", "I will start paying next week", "Is the shop open?", "", null}) {
            assertThat(WhatsAppWebhookService.asksToStop(text)).as(String.valueOf(text)).isFalse();
            assertThat(WhatsAppWebhookService.asksToStart(text)).as(String.valueOf(text)).isFalse();
        }
    }
}
