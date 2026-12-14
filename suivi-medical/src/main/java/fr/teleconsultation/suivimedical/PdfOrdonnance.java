package fr.teleconsultation.suivimedical;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.json.JsonObject;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

final class PdfOrdonnance {

    private PdfOrdonnance() {
    }

    static byte[] creer(UUID rendezVous, String patient, String medecin, JsonObject ordonnance) throws IOException {
        try (var document = new PDDocument();
             var fichier = new ByteArrayOutputStream();
             var police = PDDocument.class.getResourceAsStream(
                     "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            if (police == null) {
                throw new IOException("Police de l'ordonnance introuvable.");
            }
            PDType0Font font = PDType0Font.load(document, police);
            document.getDocumentInformation().setTitle("Ordonnance de démonstration");
            List<String> contenu = new ArrayList<>();
            contenu.add("Rendez-vous  " + rendezVous);
            contenu.add("Patient  " + patient);
            contenu.add("Médecin  " + medecin);
            contenu.add("Émise le  " + ZonedDateTime.now(java.time.ZoneId.of("Europe/Paris"))
                    .format(DateTimeFormatter.ofPattern("d MMMM yyyy à HH:mm", Locale.FRANCE)));
            contenu.add("");

            for (var ligne : ordonnance.getJsonArray("medicaments").getValuesAs(JsonObject.class)) {
                contenu.add(ligne.getString("nom"));
                contenu.add("Posologie  " + ligne.getString("posologie"));
                contenu.add("Durée  " + ligne.getString("duree"));
                contenu.add("");
            }

            String instructions = ordonnance.getString("instructions");
            if (!instructions.isBlank()) {
                contenu.add("Consignes");
                contenu.addAll(instructions.lines().toList());
            }

            List<String> lignes = new ArrayList<>();
            for (String ligne : contenu) {
                lignes.addAll(repartir(ligne, font));
            }
            for (int debut = 0; debut < lignes.size(); debut += 39) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (var dessin = new PDPageContentStream(document, page)) {
                    texte(dessin, font, 22, 785, "Ordonnance");
                    texte(dessin, font, 11, 762, "Document de démonstration");
                    dessin.moveTo(48, 749);
                    dessin.lineTo(547, 749);
                    dessin.stroke();
                    float y = 724;
                    for (String ligne : lignes.subList(debut, Math.min(debut + 39, lignes.size()))) {
                        texte(dessin, font, 11, y, ligne);
                        y -= 16;
                    }
                    texte(dessin, font, 10, 45, "Page " + (debut / 39 + 1));
                }
            }
            document.save(fichier);
            return fichier.toByteArray();
        }
    }

    private static List<String> repartir(String chaine, PDType0Font police) throws IOException {
        List<String> lignes = new ArrayList<>();
        StringBuilder ligne = new StringBuilder();
        float largeur = 0;
        for (String mot : chaine.strip().split("\\s+")) {
            float largeurMot = police.getStringWidth(mot) * 11 / 1000;
            if (!ligne.isEmpty() && largeur + largeurMot + 4 > 490) {
                lignes.add(ligne.toString());
                ligne.setLength(0);
                largeur = 0;
            }
            if (!ligne.isEmpty()) {
                ligne.append(' ');
                largeur += 4;
            }
            for (int index = 0; index < mot.length(); ) {
                int point = mot.codePointAt(index);
                String lettre = Character.toString(point);
                float pas = police.getStringWidth(lettre) * 11 / 1000;
                if (largeur + pas > 490) {
                    lignes.add(ligne.toString());
                    ligne.setLength(0);
                    largeur = 0;
                }
                ligne.append(lettre);
                largeur += pas;
                index += Character.charCount(point);
            }
        }
        lignes.add(ligne.toString());
        return lignes;
    }

    private static void texte(PDPageContentStream dessin, PDType0Font police, float taille, float y, String ligne)
            throws IOException {
        dessin.beginText();
        dessin.setFont(police, taille);
        dessin.newLineAtOffset(48, y);
        dessin.showText(ligne);
        dessin.endText();
    }
}
