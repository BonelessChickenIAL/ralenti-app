package es.ralenti.ui;

/** Lo que la interfaz necesita del resto de la app. */
public interface Host {
    Model model();

    void act(int action, Object arg);
}
