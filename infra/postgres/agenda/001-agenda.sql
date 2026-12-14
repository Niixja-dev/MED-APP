CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE creneau (
    id uuid PRIMARY KEY,
    medecin_id text NOT NULL,
    debut timestamptz NOT NULL,
    fin timestamptz NOT NULL,
    CHECK (fin > debut),
    EXCLUDE USING gist (medecin_id WITH =, tstzrange(debut, fin, '[)') WITH &&)
);

CREATE INDEX creneau_debut ON creneau (debut);

CREATE TABLE rendez_vous (
    id uuid PRIMARY KEY,
    creneau_id uuid NOT NULL REFERENCES creneau (id),
    patient_id text NOT NULL,
    motif varchar(500) NOT NULL,
    statut text NOT NULL CHECK (statut IN ('EN_ATTENTE', 'CONFIRME', 'REFUSE', 'ANNULE', 'TERMINE', 'REPORTE', 'PATIENT_ABSENT')),
    urgence boolean NOT NULL DEFAULT false,
    remplace_par uuid REFERENCES rendez_vous (id),
    annule_le timestamptz,
    termine_le timestamptz,
    CHECK ((statut = 'ANNULE') = (annule_le IS NOT NULL))
    ,CHECK ((statut = 'TERMINE') = (termine_le IS NOT NULL))
);

CREATE UNIQUE INDEX rendez_vous_actif_par_creneau
    ON rendez_vous (creneau_id) WHERE statut IN ('EN_ATTENTE', 'CONFIRME');

CREATE INDEX rendez_vous_patient ON rendez_vous (patient_id);

CREATE TABLE indisponibilite_medecin (
    id uuid PRIMARY KEY,
    medecin_id text NOT NULL,
    debut timestamptz NOT NULL,
    fin timestamptz NOT NULL,
    motif varchar(300) NOT NULL DEFAULT '',
    CHECK (fin > debut),
    EXCLUDE USING gist (medecin_id WITH =, tstzrange(debut, fin, '[)') WITH &&)
);
