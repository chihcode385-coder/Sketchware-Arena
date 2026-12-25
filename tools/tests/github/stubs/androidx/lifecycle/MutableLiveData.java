package androidx.lifecycle;
public class MutableLiveData<T> {
    private T value;
    public MutableLiveData(T value) { this.value = value; }
    public T getValue() { return value; }
    public void setValue(T value) { this.value = value; }
}
