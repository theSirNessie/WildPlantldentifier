
package com.example.wildplantidentifier;

import android.Manifest;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.tasks.CancellationTokenSource;

import org.tensorflow.lite.Interpreter;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Locale;

public class PlantIdentificationActivity extends AppCompatActivity {

    private static final String MODEL_FILE =
            "plant_model_6classes.tflite";

    private static final float CONFIDENCE_THRESHOLD = 0.70f;

    private ActivityResultLauncher<Void> cameraLauncher;
    private ActivityResultLauncher<String> imagePickerLauncher;
    private ActivityResultLauncher<String[]> locationPermissionLauncher;

    private Interpreter tflite;
    private Bitmap selectedBitmap;

    private FusedLocationProviderClient fusedLocationClient;

    private double plantLatitude;
    private double plantLongitude;
    private boolean hasPlantLocation = false;

    // סדר המחלקות חייב להיות זהה לסדר באימון המודל
    private final String[] classNames = {
            "כלנית מצויה",
            "חרצית עטורה",
            "רקפת מצויה",
            "נענע ארוכת־עלים",
            "מרווה",
            "צמח לא מוכר"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_plant_identification);

        try {
            tflite = new Interpreter(loadModelFile());
        } catch (IOException e) {
            e.printStackTrace();
            Toast.makeText(
                    this,
                    "שגיאה בטעינת מודל הזיהוי",
                    Toast.LENGTH_LONG
            ).show();
        }

        fusedLocationClient =
                LocationServices.getFusedLocationProviderClient(this);

        ImageView selectedPlantImage =
                findViewById(R.id.selectedPlantImage);

        Button chooseImageButton =
                findViewById(R.id.chooseImageButton);

        Button backButton =
                findViewById(R.id.backButton);

        Button takePhotoButton =
                findViewById(R.id.takePhotoButton);

        // בקשת הרשאת מיקום
        locationPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                permissions -> {

                    Boolean fineLocation = permissions.get(
                            Manifest.permission.ACCESS_FINE_LOCATION);

                    Boolean coarseLocation = permissions.get(
                            Manifest.permission.ACCESS_COARSE_LOCATION);

                    if (Boolean.TRUE.equals(fineLocation) ||
                            Boolean.TRUE.equals(coarseLocation)) {

                        getPlantLocation();

                    } else {
                        hasPlantLocation = false;

                        Toast.makeText(
                                this,
                                "לא ניתנה הרשאת מיקום",
                                Toast.LENGTH_SHORT
                        ).show();
                    }
                }
        );

        // בחירת תמונה מהגלריה
        imagePickerLauncher = registerForActivityResult(
                new ActivityResultContracts.GetContent(),
                uri -> {

                    if (uri != null) {
                        selectedPlantImage.setImageURI(uri);

                        try {
                            java.io.InputStream inputStream =
                                    getContentResolver().openInputStream(uri);

                            if (inputStream != null) {
                                selectedBitmap =
                                        BitmapFactory.decodeStream(inputStream);

                                inputStream.close();
                            }

                            if (selectedBitmap != null) {
                                identifyPlant(selectedBitmap);
                            }

                        } catch (IOException e) {
                            e.printStackTrace();

                            Toast.makeText(
                                    this,
                                    "שגיאה בפתיחת התמונה",
                                    Toast.LENGTH_SHORT
                            ).show();
                        }
                    }
                }
        );

        chooseImageButton.setOnClickListener(v ->
                imagePickerLauncher.launch("image/*")
        );

        // חזרה למסך הקודם
        backButton.setOnClickListener(v -> finish());

        // התאמת המסך לגודל החלון
        ViewCompat.setOnApplyWindowInsetsListener(
                findViewById(R.id.main),
                (v, insets) -> {

                    Insets systemBars = insets.getInsets(
                            WindowInsetsCompat.Type.systemBars()
                    );

                    v.setPadding(
                            systemBars.left,
                            systemBars.top,
                            systemBars.right,
                            systemBars.bottom
                    );

                    return insets;
                }
        );

        // פתיחת המצלמה
        cameraLauncher = registerForActivityResult(
                new ActivityResultContracts.TakePicturePreview(),
                bitmap -> {

                    if (bitmap != null) {
                        selectedBitmap = bitmap;
                        selectedPlantImage.setImageBitmap(bitmap);

                        identifyPlant(bitmap);

                        // קבלת המיקום שבו צולמה התמונה
                        checkLocationPermission();
                    }
                }
        );

        takePhotoButton.setOnClickListener(v ->
                cameraLauncher.launch(null)
        );
    }

    // טעינת קובץ המודל מתוך assets
    private MappedByteBuffer loadModelFile() throws IOException {

        try (AssetFileDescriptor fileDescriptor =
                     getAssets().openFd(MODEL_FILE);

             FileInputStream inputStream =
                     new FileInputStream(fileDescriptor.getFileDescriptor());

             FileChannel fileChannel = inputStream.getChannel()) {

            long startOffset = fileDescriptor.getStartOffset();
            long declaredLength = fileDescriptor.getLength();

            return fileChannel.map(
                    FileChannel.MapMode.READ_ONLY,
                    startOffset,
                    declaredLength
            );
        }
    }

    // שינוי גודל התמונה ל-224x224
    private Bitmap prepareImage(Bitmap original) {

        return Bitmap.createScaledBitmap(
                original,
                224,
                224,
                true
        );
    }

    // המרת התמונה לנתונים שהמודל יכול לקבל
    private ByteBuffer convertImageToByteBuffer(Bitmap bitmap) {

        ByteBuffer byteBuffer = ByteBuffer.allocateDirect(
                1 * 224 * 224 * 3 * 4
        );

        byteBuffer.order(ByteOrder.nativeOrder());

        for (int y = 0; y < 224; y++) {
            for (int x = 0; x < 224; x++) {

                int pixel = bitmap.getPixel(x, y);

                float red =
                        ((pixel >> 16) & 0xFF) / 127.5f - 1.0f;

                float green =
                        ((pixel >> 8) & 0xFF) / 127.5f - 1.0f;

                float blue =
                        (pixel & 0xFF) / 127.5f - 1.0f;

                byteBuffer.putFloat(red);
                byteBuffer.putFloat(green);
                byteBuffer.putFloat(blue);
            }
        }

        byteBuffer.rewind();

        return byteBuffer;
    }

    // זיהוי הצמח באמצעות מודל הבינה המלאכותית
    private void identifyPlant(Bitmap originalBitmap) {

        if (tflite == null || originalBitmap == null) {
            return;
        }

        Bitmap resizedBitmap = prepareImage(originalBitmap);

        ByteBuffer inputBuffer =
                convertImageToByteBuffer(resizedBitmap);

        // המודל החדש מחזיר 6 הסתברויות
        float[][] output = new float[1][6];

        tflite.run(inputBuffer, output);

        // חיפוש המחלקה בעלת הביטחון הגבוה ביותר
        // מבין חמשת הצמחים המוכרים
        int bestKnownIndex = 0;
        float bestKnownConfidence = output[0][0];

        for (int i = 1; i < 5; i++) {

            if (output[0][i] > bestKnownConfidence) {
                bestKnownConfidence = output[0][i];
                bestKnownIndex = i;
            }
        }

        // הסתברות למחלקת צמח לא מוכר
        float unknownConfidence = output[0][5];

        // אם המודל מזהה צמח לא מוכר בביטחון גבוה יותר
        if (unknownConfidence > bestKnownConfidence) {

            clearPlantDetails();

            TextView resultText =
                    findViewById(R.id.identificationResult);

            resultText.setText(
                    "לא זוהה צמח מוכר\n" +
                            "ביטחון: " + String.format(
                            Locale.US,
                            "%.2f%%",
                            unknownConfidence * 100
                    )
            );

            return;
        }

        // בדיקה אם הביטחון בזיהוי צמח מוכר נמוך מ-70%
        if (bestKnownConfidence < CONFIDENCE_THRESHOLD) {

            clearPlantDetails();

            TextView resultText =
                    findViewById(R.id.identificationResult);

            resultText.setText(
                    "הזיהוי אינו ודאי\n" +
                            "ביטחון: " + String.format(
                            Locale.US,
                            "%.2f%%",
                            bestKnownConfidence * 100
                    ) +
                            "\nנסה לצלם תמונה ברורה יותר"
            );

            return;
        }

        String plantName = classNames[bestKnownIndex];

        // חיפוש הצמח במאגר המידע
        ArrayList<Plant> plants = PlantData.getPlants();

        Plant identifiedPlant = null;

        for (Plant plant : plants) {

            if (plant.getHebrewName().equals(plantName)) {
                identifiedPlant = plant;
                break;
            }
        }

        TextView resultText =
                findViewById(R.id.identificationResult);

        TextView scientificNameText =
                findViewById(R.id.scientificNameText);

        TextView confidenceText =
                findViewById(R.id.confidenceText);

        TextView descriptionText =
                findViewById(R.id.descriptionText);

        TextView habitatText =
                findViewById(R.id.habitatText);

        TextView seasonText =
                findViewById(R.id.seasonText);

        TextView safetyText =
                findViewById(R.id.safetyText);

        if (identifiedPlant != null) {

            resultText.setText(
                    identifiedPlant.getHebrewName()
            );

            scientificNameText.setText(
                    identifiedPlant.getScientificName()
            );

            confidenceText.setText(
                    "ביטחון זיהוי: " + String.format(
                            Locale.US,
                            "%.2f%%",
                            bestKnownConfidence * 100
                    )
            );

            descriptionText.setText(
                    identifiedPlant.getDescription()
            );

            habitatText.setText(
                    identifiedPlant.getHabitat()
            );

            seasonText.setText(
                    identifiedPlant.getFloweringSeason()
            );

            safetyText.setText(
                    identifiedPlant.getSafetyInfo()
            );

        } else {

            clearPlantDetails();

            resultText.setText(
                    "לא נמצא מידע על הצמח במאגר"
            );
        }
    }

    // ניקוי פרטי הצמח מהמסך
    private void clearPlantDetails() {

        TextView scientificNameText =
                findViewById(R.id.scientificNameText);

        TextView confidenceText =
                findViewById(R.id.confidenceText);

        TextView descriptionText =
                findViewById(R.id.descriptionText);

        TextView habitatText =
                findViewById(R.id.habitatText);

        TextView seasonText =
                findViewById(R.id.seasonText);

        TextView safetyText =
                findViewById(R.id.safetyText);

        scientificNameText.setText("");
        confidenceText.setText("");
        descriptionText.setText("");
        habitatText.setText("");
        seasonText.setText("");
        safetyText.setText("");
    }

    // בדיקת הרשאות מיקום
    private void checkLocationPermission() {

        boolean fineLocation = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;

        boolean coarseLocation = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;

        if (fineLocation || coarseLocation) {

            getPlantLocation();

        } else {

            locationPermissionLauncher.launch(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            });
        }
    }

    // קבלת המיקום הנוכחי
    @SuppressWarnings("MissingPermission")
    private void getPlantLocation() {

        boolean fineLocation = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;

        boolean coarseLocation = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED;

        if (!fineLocation && !coarseLocation) {
            return;
        }

        CancellationTokenSource cancellationTokenSource =
                new CancellationTokenSource();

        fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                cancellationTokenSource.getToken()
        ).addOnSuccessListener(location -> {

            if (location != null) {

                plantLatitude = location.getLatitude();
                plantLongitude = location.getLongitude();

                hasPlantLocation = true;

                Toast.makeText(
                        this,
                        "המיקום נשמר בהצלחה",
                        Toast.LENGTH_SHORT
                ).show();

            } else {

                hasPlantLocation = false;

                Toast.makeText(
                        this,
                        "לא הצלחנו לקבל מיקום. בדוק שה-GPS מופעל",
                        Toast.LENGTH_LONG
                ).show();
            }

        }).addOnFailureListener(e -> {

            hasPlantLocation = false;

            Toast.makeText(
                    this,
                    "אירעה שגיאה בקבלת המיקום",
                    Toast.LENGTH_SHORT
            ).show();
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        if (tflite != null) {
            tflite.close();
            tflite = null;
        }
    }
}
