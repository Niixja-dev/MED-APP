ALTER TABLE rendez_vous DROP CONSTRAINT IF EXISTS rendez_vous_statut_check;
ALTER TABLE rendez_vous ADD CONSTRAINT rendez_vous_statut_check
    CHECK (statut IN ('EN_ATTENTE', 'CONFIRME', 'REFUSE', 'ANNULE', 'TERMINE'));

ALTER TABLE rendez_vous ADD COLUMN IF NOT EXISTS termine_le timestamptz;
ALTER TABLE rendez_vous DROP CONSTRAINT IF EXISTS rendez_vous_termine_le_check;
ALTER TABLE rendez_vous ADD CONSTRAINT rendez_vous_termine_le_check
    CHECK ((statut = 'TERMINE') = (termine_le IS NOT NULL));

DROP INDEX IF EXISTS rendez_vous_actif_par_creneau;
CREATE UNIQUE INDEX rendez_vous_actif_par_creneau
    ON rendez_vous (creneau_id) WHERE statut IN ('EN_ATTENTE', 'CONFIRME');
