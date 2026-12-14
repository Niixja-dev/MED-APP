ALTER TABLE rendez_vous DROP CONSTRAINT IF EXISTS rendez_vous_statut_check;
ALTER TABLE rendez_vous ADD CONSTRAINT rendez_vous_statut_check
    CHECK (statut IN ('EN_ATTENTE', 'CONFIRME', 'REFUSE', 'ANNULE', 'TERMINE', 'REPORTE', 'PATIENT_ABSENT'));
ALTER TABLE rendez_vous ADD COLUMN IF NOT EXISTS urgence boolean NOT NULL DEFAULT false;
ALTER TABLE rendez_vous ADD COLUMN IF NOT EXISTS remplace_par uuid REFERENCES rendez_vous (id);
CREATE UNIQUE INDEX IF NOT EXISTS rendez_vous_remplace_par ON rendez_vous (remplace_par) WHERE remplace_par IS NOT NULL;
CREATE TABLE IF NOT EXISTS indisponibilite_medecin (
    id uuid PRIMARY KEY,
    medecin_id text NOT NULL,
    debut timestamptz NOT NULL,
    fin timestamptz NOT NULL,
    motif varchar(300) NOT NULL DEFAULT '',
    CHECK (fin > debut),
    EXCLUDE USING gist (medecin_id WITH =, tstzrange(debut, fin, '[)') WITH &&)
);
